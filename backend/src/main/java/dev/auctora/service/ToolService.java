package dev.auctora.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ToolService {
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final MockSaasService mockSaas;

    public ToolService(JdbcClient jdbc, ObjectMapper mapper, MockSaasService mockSaas) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.mockSaas = mockSaas;
    }

    public List<ToolView> list(String workspaceId) {
        return jdbc.sql("""
                        SELECT id, workspace_id, name, title, description, category, risk_level, input_schema,
                               credential_id, enabled, builtin, created_at
                        FROM tools WHERE workspace_id = :ws ORDER BY category ASC, name ASC
                        """)
                .param("ws", workspaceId)
                .query((rs, rowNum) -> mapView(rs))
                .list();
    }

    public List<ToolRow> rows(String workspaceId) {
        return jdbc.sql("""
                        SELECT id, workspace_id, name, title, description, category, risk_level, input_schema,
                               credential_id, enabled, builtin, created_at
                        FROM tools WHERE workspace_id = :ws ORDER BY name ASC
                        """)
                .param("ws", workspaceId)
                .query((rs, rowNum) -> mapRow(rs))
                .list();
    }

    public ToolRow byName(String workspaceId, String name) {
        return jdbc.sql("""
                        SELECT id, workspace_id, name, title, description, category, risk_level, input_schema,
                               credential_id, enabled, builtin, created_at
                        FROM tools WHERE workspace_id = :ws AND name = :name
                        """)
                .param("ws", workspaceId)
                .param("name", name)
                .query((rs, rowNum) -> mapRow(rs))
                .optional()
                .orElseThrow(() -> ApiException.notFound("tool_not_found", "Tool '" + name + "' is not registered in this workspace."));
    }

    public ToolRow byId(String workspaceId, String id) {
        return jdbc.sql("""
                        SELECT id, workspace_id, name, title, description, category, risk_level, input_schema,
                               credential_id, enabled, builtin, created_at
                        FROM tools WHERE workspace_id = :ws AND id = :id
                        """)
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
                                           credential_id, enabled, builtin, created_at)
                        VALUES (:id, :ws, :name, :title, :desc, :cat, :risk, :schema, :cred, TRUE, TRUE, :at)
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

    /**
     * Lightweight schema validation for the subset of JSON Schema we use in M1:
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
     * Executes a built-in tool. The credential is injected by the caller (credential broker)
     * and marked internal args are never logged.
     */
    public Object execute(ToolRow tool, Map<String, Object> args, String credential) {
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

    public JsonNode schema(ToolRow tool) {
        try {
            return mapper.readTree(tool.inputSchema());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private ToolView mapView(java.sql.ResultSet rs) throws java.sql.SQLException {
        ToolRow row = mapRow(rs);
        return new ToolView(row.id(), row.workspaceId(), row.name(), row.title(), row.description(), row.category(),
                row.riskLevel(), schema(row), row.credentialId(), row.enabled(), row.builtin());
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
                rs.getObject("created_at", OffsetDateTime.class));
    }

    public record ToolRow(String id, String workspaceId, String name, String title, String description, String category,
                          String riskLevel, String inputSchema, String credentialId, boolean enabled, boolean builtin,
                          OffsetDateTime createdAt) {
    }

    public record ToolView(String id, String workspaceId, String name, String title, String description,
                           String category, String riskLevel, JsonNode inputSchema, String credentialId,
                           boolean enabled, boolean builtin) {
    }
}
