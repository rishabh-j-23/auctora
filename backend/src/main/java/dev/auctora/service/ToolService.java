package dev.auctora.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class ToolService {
    private static final String TOOL_COLUMNS = """
            id, workspace_id, name, title, description, category, risk_level, input_schema,
            credential_id, enabled, builtin, target_url, http_method, created_at
            """;
    private static final List<String> CATEGORIES = List.of("READ", "WRITE");
    private static final List<String> RISK_LEVELS = List.of("LOW", "MEDIUM", "HIGH");
    private static final List<String> HTTP_METHODS = List.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final int MAX_RESPONSE_BYTES = 65536;

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final MockSaasService mockSaas;
    private final AuditService audit;
    private final RestClient restClient;
    private final boolean allowLocalHttp;

    public ToolService(JdbcClient jdbc, ObjectMapper mapper, MockSaasService mockSaas, AuditService audit,
                       @Value("${auctora.tools.allow-local-http:false}") boolean allowLocalHttp) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.mockSaas = mockSaas;
        this.audit = audit;
        this.allowLocalHttp = allowLocalHttp;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(15));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    public List<ToolView> list(String workspaceId) {
        return jdbc.sql("SELECT " + TOOL_COLUMNS + " FROM tools WHERE workspace_id = :ws ORDER BY category ASC, name ASC")
                .param("ws", workspaceId)
                .query((rs, rowNum) -> mapView(rs))
                .list();
    }

    public List<ToolRow> rows(String workspaceId) {
        return jdbc.sql("SELECT " + TOOL_COLUMNS + " FROM tools WHERE workspace_id = :ws ORDER BY name ASC")
                .param("ws", workspaceId)
                .query((rs, rowNum) -> mapRow(rs))
                .list();
    }

    public ToolRow byName(String workspaceId, String name) {
        return jdbc.sql("SELECT " + TOOL_COLUMNS + " FROM tools WHERE workspace_id = :ws AND name = :name")
                .param("ws", workspaceId)
                .param("name", name)
                .query((rs, rowNum) -> mapRow(rs))
                .optional()
                .orElseThrow(() -> ApiException.notFound("tool_not_found", "Tool '" + name + "' is not registered in this workspace."));
    }

    public ToolRow byId(String workspaceId, String id) {
        return jdbc.sql("SELECT " + TOOL_COLUMNS + " FROM tools WHERE workspace_id = :ws AND id = :id")
                .param("ws", workspaceId)
                .param("id", id)
                .query((rs, rowNum) -> mapRow(rs))
                .optional()
                .orElseThrow(() -> ApiException.notFound("tool_not_found", "Tool not found."));
    }

    public ToolRow seedBuiltin(String workspaceId, String name, String title, String description, String category,
                               String riskLevel, String inputSchemaJson, String credentialId) {
        String id = dev.auctora.common.Ids.uuid();
        jdbc.sql("""
                        INSERT INTO tools (id, workspace_id, name, title, description, category, risk_level, input_schema,
                                           credential_id, enabled, builtin, target_url, http_method, created_at)
                        VALUES (:id, :ws, :name, :title, :desc, :cat, :risk, :schema, :cred, TRUE, TRUE, NULL, 'POST', :at)
                        """)
                .param("id", id)
                .param("ws", workspaceId)
                .param("name", name)
                .param("title", title)
                .param("desc", description)
                .param("cat", category)
                .param("risk", riskLevel)
                .param("schema", inputSchemaJson)
                .param("cred", credentialId)
                .param("at", dev.auctora.common.Ids.now())
                .update();
        return byId(workspaceId, id);
    }

    /** Creates a user-defined tool backed by an HTTP execution target. */
    public ToolView create(String workspaceId, String userId, ToolInput in) {
        ValidatedTool valid = validate(in);
        ensureNameAvailable(workspaceId, valid.name);
        ensureCredentialExists(workspaceId, valid.credentialId);
        String id = Ids.uuid();
        jdbc.sql("""
                        INSERT INTO tools (id, workspace_id, name, title, description, category, risk_level, input_schema,
                                           credential_id, enabled, builtin, target_url, http_method, created_at)
                        VALUES (:id, :ws, :name, :title, :desc, :cat, :risk, :schema, :cred, :enabled, FALSE,
                                :url, :method, :at)
                        """)
                .param("id", id)
                .param("ws", workspaceId)
                .param("name", valid.name)
                .param("title", valid.title)
                .param("desc", valid.description)
                .param("cat", valid.category)
                .param("risk", valid.riskLevel)
                .param("schema", valid.schemaJson)
                .param("cred", valid.credentialId)
                .param("enabled", valid.enabled)
                .param("url", valid.targetUrl)
                .param("method", valid.httpMethod)
                .param("at", Ids.now())
                .update();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("toolId", id);
        payload.put("name", valid.name);
        payload.put("category", valid.category);
        payload.put("httpMethod", valid.httpMethod);
        audit.log(workspaceId, "tool.created", payload);
        return view(byId(workspaceId, id));
    }

    /** Updates a user-defined tool; built-in demo tools are immutable except for `enabled`. */
    public ToolView update(String workspaceId, String userId, String toolId, ToolInput in) {
        ToolRow existing = byId(workspaceId, toolId);
        if (existing.builtin()) {
            throw ApiException.badRequest("builtin_tool_immutable", "Built-in tools cannot be edited; toggle enabled instead.");
        }
        ValidatedTool valid = validate(in);
        if (!existing.name().equals(valid.name)) {
            throw ApiException.badRequest("invalid_tool", "Tool name cannot be changed after creation.");
        }
        ensureCredentialExists(workspaceId, valid.credentialId);
        jdbc.sql("""
                        UPDATE tools SET title = :title, description = :desc, category = :cat, risk_level = :risk,
                                         input_schema = :schema, credential_id = :cred, enabled = :enabled,
                                         target_url = :url, http_method = :method
                        WHERE workspace_id = :ws AND id = :id
                        """)
                .param("title", valid.title)
                .param("desc", valid.description)
                .param("cat", valid.category)
                .param("risk", valid.riskLevel)
                .param("schema", valid.schemaJson)
                .param("cred", valid.credentialId)
                .param("enabled", valid.enabled)
                .param("url", valid.targetUrl)
                .param("method", valid.httpMethod)
                .param("ws", workspaceId)
                .param("id", toolId)
                .update();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("toolId", toolId);
        payload.put("name", valid.name);
        payload.put("category", valid.category);
        audit.log(workspaceId, "tool.updated", payload);
        return view(byId(workspaceId, toolId));
    }

    public void delete(String workspaceId, String userId, String toolId) {
        ToolRow existing = byId(workspaceId, toolId);
        if (existing.builtin()) {
            throw ApiException.badRequest("builtin_tool_immutable", "Built-in tools cannot be deleted; remove demo data instead.");
        }
        jdbc.sql("DELETE FROM tools WHERE workspace_id = :ws AND id = :id")
                .param("ws", workspaceId)
                .param("id", toolId)
                .update();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("toolId", toolId);
        payload.put("name", existing.name());
        audit.log(workspaceId, "tool.deleted", payload);
    }

    private ValidatedTool validate(ToolInput in) {
        if (in == null) {
            throw ApiException.badRequest("invalid_tool", "Tool details are required.");
        }
        String name = in.name() == null ? "" : in.name().trim();
        if (!name.matches("[a-z][a-z0-9_.-]{1,119}")) {
            throw ApiException.badRequest("invalid_tool",
                    "Tool name must be 2–120 lowercase characters starting with a letter (letters, digits, dots, dashes, underscores).");
        }
        String title = trimTo(in.title(), 160);
        if (title.isEmpty()) {
            throw ApiException.badRequest("invalid_tool", "Tool title is required.");
        }
        String description = trimTo(in.description(), 1200);
        String category = in.category() == null ? "" : in.category().trim().toUpperCase(Locale.ROOT);
        if (!CATEGORIES.contains(category)) {
            throw ApiException.badRequest("invalid_tool", "Category must be READ or WRITE.");
        }
        String riskLevel = in.riskLevel() == null || in.riskLevel().isBlank()
                ? "LOW" : in.riskLevel().trim().toUpperCase(Locale.ROOT);
        if (!RISK_LEVELS.contains(riskLevel)) {
            throw ApiException.badRequest("invalid_tool", "Risk level must be LOW, MEDIUM or HIGH.");
        }
        String schemaJson;
        if (in.inputSchema() == null || !in.inputSchema().isObject()) {
            throw ApiException.badRequest("invalid_tool", "Input schema must be a JSON object.");
        }
        try {
            schemaJson = mapper.writeValueAsString(in.inputSchema());
        } catch (JsonProcessingException e) {
            throw ApiException.badRequest("invalid_tool", "Input schema is invalid.");
        }
        if (schemaJson.length() > 16000) {
            throw ApiException.badRequest("invalid_tool", "Input schema is too large.");
        }
        String targetUrl = validateTargetUrl(in.targetUrl(), false);
        String method = in.httpMethod() == null || in.httpMethod().isBlank()
                ? "POST" : in.httpMethod().trim().toUpperCase(Locale.ROOT);
        if (!HTTP_METHODS.contains(method)) {
            throw ApiException.badRequest("invalid_tool", "HTTP method must be GET, POST, PUT, PATCH or DELETE.");
        }
        String credentialId = in.credentialId() == null || in.credentialId().isBlank() ? null : in.credentialId().trim();
        return new ValidatedTool(name, title, description, category, riskLevel, schemaJson,
                credentialId, in.enabled() == null || in.enabled(), targetUrl, method);
    }

    private String validateTargetUrl(String raw, boolean resolveDns) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.badRequest("invalid_target_url", "An HTTPS execution endpoint is required.");
        }
        String url = raw.trim().replaceAll("/+$", "");
        if (url.length() > 1000) {
            throw ApiException.badRequest("invalid_target_url", "Execution endpoint is too long.");
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("invalid_target_url", "Execution endpoint is not a valid URL.");
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (host == null || uri.getUserInfo() != null || uri.getFragment() != null
                || uri.getPort() < -1 || uri.getPort() > 65535) {
            throw ApiException.badRequest("invalid_target_url", "Execution endpoint is not a valid URL.");
        }
        boolean loopbackHost = host.equalsIgnoreCase("localhost")
                || host.equals("127.0.0.1") || host.equals("::1");
        boolean localDevAllowed = allowLocalHttp && loopbackHost && "http".equalsIgnoreCase(scheme);
        if ("http".equalsIgnoreCase(scheme)) {
            if (!localDevAllowed) {
                throw ApiException.badRequest("invalid_target_url",
                        "HTTPS is required for custom tool endpoints (dev allows http://localhost).");
            }
        } else if (!"https".equalsIgnoreCase(scheme)) {
            throw ApiException.badRequest("invalid_target_url", "Execution endpoint must use https://.");
        }
        // Check IP literals immediately; DNS hostnames are checked before execution (the host may only
        // become resolvable inside the app's network or after config is saved).
        boolean ipLiteral = host.matches("\\d{1,3}(\\.\\d{1,3}){3}") || host.indexOf(':') >= 0;
        if (resolveDns || ipLiteral) {
            try {
                for (InetAddress address : InetAddress.getAllByName(host)) {
                    boolean privateAddress = address.isLoopbackAddress() || address.isLinkLocalAddress()
                            || address.isSiteLocalAddress() || address.isAnyLocalAddress() || address.isMulticastAddress();
                    if (privateAddress && !(localDevAllowed && address.isLoopbackAddress())) {
                        throw ApiException.badRequest("invalid_target_url",
                                "Execution endpoint resolves to a private or loopback address.");
                    }
                }
            } catch (UnknownHostException e) {
                if (resolveDns) {
                    throw ApiException.badRequest("tool_execution_error", "Execution endpoint host cannot be resolved.");
                }
            }
        }
        return url;
    }

    private void ensureNameAvailable(String workspaceId, String name) {
        Integer existing = jdbc.sql("SELECT COUNT(*) FROM tools WHERE workspace_id = :ws AND name = :name")
                .param("ws", workspaceId).param("name", name).query(Integer.class).single();
        if (existing != null && existing > 0) {
            throw ApiException.conflict("tool_exists", "A tool with this name already exists in the workspace.");
        }
    }

    private void ensureCredentialExists(String workspaceId, String credentialId) {
        if (credentialId == null) return;
        Integer found = jdbc.sql("SELECT COUNT(*) FROM credentials WHERE workspace_id = :ws AND id = :id")
                .param("ws", workspaceId).param("id", credentialId).query(Integer.class).single();
        if (found == null || found == 0) {
            throw ApiException.badRequest("invalid_credential", "Credential not found in this workspace.");
        }
    }

    private static String trimTo(String value, int max) {
        String cleaned = value == null ? "" : value.trim();
        return cleaned.length() > max ? cleaned.substring(0, max) : cleaned;
    }

    /**
     * Lightweight schema validation for the subset of JSON Schema we use:
     * required fields and top-level primitive types.
     */
    public void validateArguments(ToolRow tool, Map<String, Object> args) {
        final Map<String, Object> safeArgs = args == null ? Map.of() : args;
        JsonNode schema;
        try {
            schema = mapper.readTree(tool.inputSchema());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Tool schema is invalid for " + tool.name(), e);
        }
        JsonNode required = schema.path("required");
        if (required.isArray()) {
            for (JsonNode req : required) {
                String field = req.asText();
                Object value = safeArgs.get(field);
                if (value == null || (value instanceof String s && s.isBlank())) {
                    throw ApiException.badRequest("invalid_arguments", "Missing required argument: " + field);
                }
            }
        }
        JsonNode properties = schema.path("properties");
        if (properties.isObject()) {
            properties.fields().forEachRemaining(entry -> {
                String field = entry.getKey();
                Object value = safeArgs.get(field);
                if (value == null) {
                    return;
                }
                String type = entry.getValue().path("type").asText("");
                boolean ok = switch (type) {
                    case "string" -> value instanceof String;
                    case "number" -> value instanceof Number || value instanceof String s && s.matches("-?\\d+(\\.\\d+)?");
                    case "integer" -> value instanceof Number n ? n.doubleValue() == Math.rint(n.doubleValue()) : value instanceof String s && s.matches("-?\\d+");
                    case "boolean" -> value instanceof Boolean;
                    case "object" -> value instanceof Map;
                    case "array" -> value instanceof List;
                    default -> true;
                };
                if (!ok) {
                    throw ApiException.badRequest("invalid_arguments", "Argument '" + field + "' must be of type " + type + ".");
                }
            });
        }
    }

    /**
     * Executes a tool. Built-in tools use the in-process mock SaaS; user-defined tools call
     * their configured HTTP endpoint through the same gateway policy/credential/audit pipeline.
     * The credential is injected by the caller (credential broker) and marked internal args are never logged.
     */
    public Object execute(ToolRow tool, Map<String, Object> args, String credential) {
        if (!tool.builtin()) {
            return executeHttp(tool, args, credential);
        }
        Map<String, Object> internal = new LinkedHashMap<>(args == null ? Map.of() : args);
        internal.put("_workspace", tool.workspaceId());
        return switch (tool.name()) {
            case "crm.get_customer" -> mockSaas.getCustomer(internal);
            case "billing.get_order" -> mockSaas.getOrder(internal);
            case "billing.issue_refund" -> mockSaas.issueRefund(internal, credential);
            case "kb.search_ticket" -> mockSaas.searchTicket(internal);
            default -> throw ApiException.badRequest("unknown_tool", "No executor is registered for tool '" + tool.name() + "'.");
        };
    }

    private Object executeHttp(ToolRow tool, Map<String, Object> args, String credential) {
        // Resolve DNS before connecting to reject private/loopback targets (limits DNS-rebinding exposure).
        String url = validateTargetUrl(tool.targetUrl(), true);
        String method = tool.httpMethod() == null ? "POST" : tool.httpMethod().toUpperCase(Locale.ROOT);
        if (!HTTP_METHODS.contains(method)) {
            throw ApiException.badRequest("invalid_tool", "Unsupported HTTP method for tool '" + tool.name() + "'.");
        }
        Map<String, Object> safeArgs = args == null ? Map.of() : args;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        if (credential != null && !credential.isBlank()) {
            headers.put("Authorization", "Bearer " + credential);
        }
        String body;
        if ("GET".equals(method) || "DELETE".equals(method)) {
            body = null;
            url += queryString(safeArgs);
        } else {
            headers.put("Content-Type", "application/json");
            try {
                body = mapper.writeValueAsString(safeArgs);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        }
        var request = restClient.method(HttpMethod.valueOf(method))
                .uri(url)
                .headers(h -> headers.forEach(h::set));
        try {
            String response = (body == null ? request : request.contentType(MediaType.APPLICATION_JSON).body(body))
                    .exchange((req, res) -> {
                        String text = new String(res.getBody().readNBytes(MAX_RESPONSE_BYTES), StandardCharsets.UTF_8);
                        if (res.getStatusCode().isError()) {
                            throw new EndpointException(res.getStatusCode().value(), text);
                        }
                        return text;
                    });
            if (response == null || response.isBlank()) {
                return Map.of();
            }
            try {
                JsonNode node = mapper.readTree(response);
                if (node != null && (node.isObject() || node.isArray())) {
                    return node;
                }
            } catch (JsonProcessingException ignored) {
                // Plain-text response is returned as-is.
            }
            return response.length() > 2000 ? response.substring(0, 2000) : response;
        } catch (EndpointException e) {
            throw ApiException.badRequest("tool_execution_error",
                    "Tool endpoint returned HTTP " + e.status + ": " + sanitize(e.body, credential));
        } catch (RestClientException e) {
            throw ApiException.badRequest("tool_execution_error",
                    "Could not reach the tool endpoint: " + sanitize(e.getMessage(), credential));
        }
    }

    private static String queryString(Map<String, Object> args) {
        if (args.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("?");
        for (Map.Entry<String, Object> entry : args.entrySet()) {
            if (sb.length() > 1) sb.append('&');
            sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(String.valueOf(entry.getValue()), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    private static String sanitize(String text, String credential) {
        String cleaned = text == null ? "no response body" : text.replaceAll("\\s+", " ").trim();
        if (credential != null && !credential.isBlank()) {
            cleaned = cleaned.replace(credential, "***");
        }
        return cleaned.length() > 200 ? cleaned.substring(0, 200) + "…" : cleaned;
    }

    private static final class EndpointException extends RuntimeException {
        final int status;
        final String body;

        EndpointException(int status, String body) {
            super("HTTP " + status);
            this.status = status;
            this.body = body;
        }
    }

    public JsonNode schema(ToolRow tool) {
        try {
            return mapper.readTree(tool.inputSchema());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private ToolView mapView(java.sql.ResultSet rs) throws java.sql.SQLException {
        ToolRow row = mapRow(rs);
        return view(row);
    }

    private ToolView view(ToolRow row) {
        return new ToolView(row.id(), row.workspaceId(), row.name(), row.title(), row.description(), row.category(),
                row.riskLevel(), schema(row), row.credentialId(), row.enabled(), row.builtin(),
                row.targetUrl(), row.httpMethod());
    }

    private ToolRow mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ToolRow(
                rs.getString("id"),
                rs.getString("workspace_id"),
                rs.getString("name"),
                rs.getString("title"),
                rs.getString("description"),
                rs.getString("category"),
                rs.getString("risk_level"),
                rs.getString("input_schema"),
                rs.getString("credential_id"),
                rs.getBoolean("enabled"),
                rs.getBoolean("builtin"),
                rs.getString("target_url"),
                rs.getString("http_method"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    public record ToolInput(String name, String title, String description, String category, String riskLevel,
                            JsonNode inputSchema, String credentialId, Boolean enabled, String targetUrl,
                            String httpMethod) {
    }

    private record ValidatedTool(String name, String title, String description, String category, String riskLevel,
                                 String schemaJson, String credentialId, boolean enabled, String targetUrl,
                                 String httpMethod) {
    }

    public record ToolRow(String id, String workspaceId, String name, String title, String description, String category,
                          String riskLevel, String inputSchema, String credentialId, boolean enabled, boolean builtin,
                          String targetUrl, String httpMethod, OffsetDateTime createdAt) {
    }

    public record ToolView(String id, String workspaceId, String name, String title, String description,
                           String category, String riskLevel, JsonNode inputSchema, String credentialId,
                           boolean enabled, boolean builtin, String targetUrl, String httpMethod) {
    }
}
