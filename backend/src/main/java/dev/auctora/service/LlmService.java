package dev.auctora.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class LlmService {
    public static final List<String> PROVIDERS = List.of("OPENAI", "ANTHROPIC", "OPENAI_COMPATIBLE", "OPENCODE_GO");
    private static final String OPENAI_DEFAULT_BASE = "https://api.openai.com/v1";
    private static final String ANTHROPIC_DEFAULT_BASE = "https://api.anthropic.com";
    private static final String OPENCODE_GO_DEFAULT_BASE = "https://opencode.ai/inference/go/openai/v1";

    private final JdbcClient jdbc;
    private final CryptoService crypto;
    private final AuditService audit;
    private final ObjectMapper mapper;
    private final RestClient restClient;

    public LlmService(JdbcClient jdbc, CryptoService crypto, AuditService audit, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.audit = audit;
        this.mapper = mapper;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(45));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    public Optional<Row> findSettings(String workspaceId) {
        return jdbc.sql("""
                        SELECT workspace_id, provider, model, base_url, api_key_ciphertext, updated_at, updated_by
                        FROM llm_settings WHERE workspace_id = :ws
                        """)
                .param("ws", workspaceId)
                .query((rs, rowNum) -> new Row(
                        rs.getString("workspace_id"),
                        rs.getString("provider"),
                        rs.getString("model"),
                        rs.getString("base_url"),
                        rs.getString("api_key_ciphertext"),
                        rs.getObject("updated_at", OffsetDateTime.class),
                        rs.getString("updated_by")))
                .optional();
    }

    /** Settings with the API key decrypted, for provider calls only. Never return this to controllers. */
    public Optional<ActiveSettings> activeSettings(String workspaceId) {
        return findSettings(workspaceId)
                .filter(row -> row.apiKeyCiphertext() != null && !row.apiKeyCiphertext().isBlank())
                .map(row -> new ActiveSettings(workspaceId, row.provider(), row.model(), row.baseUrl(),
                        crypto.decrypt("llm:" + workspaceId, row.apiKeyCiphertext())));
    }

    public SettingsView view(String workspaceId) {
        return findSettings(workspaceId)
                .map(row -> new SettingsView(row.provider(), row.model(), row.baseUrl(),
                        row.apiKeyCiphertext() != null && !row.apiKeyCiphertext().isBlank(),
                        keyHint(workspaceId, row), row.updatedAt()))
                .orElse(new SettingsView(null, null, null, false, null, null));
    }

    private String keyHint(String workspaceId, Row row) {
        if (row.apiKeyCiphertext() == null || row.apiKeyCiphertext().isBlank()) {
            return null;
        }
        try {
            String key = crypto.decrypt("llm:" + workspaceId, row.apiKeyCiphertext());
            return key.length() <= 4 ? "••••" : "••••" + key.substring(key.length() - 4);
        } catch (Exception e) {
            return "••••";
        }
    }

    @Transactional
    public SettingsView save(String workspaceId, String userId, String provider, String model, String apiKey,
                             String baseUrl) {
        String prov = provider == null ? "" : provider.trim().toUpperCase();
        if (!PROVIDERS.contains(prov)) {
            throw ApiException.badRequest("invalid_llm_settings", "Provider must be OPENAI, ANTHROPIC, OPENAI_COMPATIBLE or OPENCODE_GO.");
        }
        if (model == null || model.isBlank()) {
            throw ApiException.badRequest("invalid_llm_settings", "Model is required.");
        }
        String url = baseUrl == null || baseUrl.isBlank() ? null : baseUrl.trim().replaceAll("/+$", "");
        if ("OPENAI_COMPATIBLE".equals(prov)) {
            if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
                throw ApiException.badRequest("invalid_llm_settings", "Base URL is required for OpenAI-compatible providers (http:// or https://).");
            }
        } else if (url != null && !(url.startsWith("http://") || url.startsWith("https://"))) {
            throw ApiException.badRequest("invalid_llm_settings", "Base URL must start with http:// or https://.");
        }

        Optional<Row> existing = findSettings(workspaceId);
        String ciphertext = existing.map(Row::apiKeyCiphertext).orElse(null);
        boolean keyUpdated = false;
        if (apiKey != null && !apiKey.isBlank()) {
            ciphertext = crypto.encrypt("llm:" + workspaceId, apiKey.trim());
            keyUpdated = true;
        }
        if (ciphertext == null) {
            throw ApiException.badRequest("invalid_llm_settings", "An API key is required the first time you configure a provider.");
        }
        OffsetDateTime now = Ids.now();
        if (existing.isPresent()) {
            jdbc.sql("""
                            UPDATE llm_settings SET provider = :prov, model = :model, base_url = :url,
                                                    api_key_ciphertext = :cipher, updated_at = :at, updated_by = :by
                            WHERE workspace_id = :ws
                            """)
                    .param("prov", prov)
                    .param("model", model.trim())
                    .param("url", url)
                    .param("cipher", ciphertext)
                    .param("at", now)
                    .param("by", userId)
                    .param("ws", workspaceId)
                    .update();
        } else {
            jdbc.sql("""
                            INSERT INTO llm_settings (workspace_id, provider, model, base_url, api_key_ciphertext, updated_at, updated_by)
                            VALUES (:ws, :prov, :model, :url, :cipher, :at, :by)
                            """)
                    .param("ws", workspaceId)
                    .param("prov", prov)
                    .param("model", model.trim())
                    .param("url", url)
                    .param("cipher", ciphertext)
                    .param("at", now)
                    .param("by", userId)
                    .update();
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("provider", prov);
        payload.put("model", model.trim());
        payload.put("keyUpdated", keyUpdated);
        audit.log(workspaceId, "llm.settings_updated", payload);
        return view(workspaceId);
    }

    @Transactional
    public void clear(String workspaceId) {
        jdbc.sql("DELETE FROM llm_settings WHERE workspace_id = :ws")
                .param("ws", workspaceId)
                .update();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("removed", true);
        audit.log(workspaceId, "llm.settings_cleared", payload);
    }

    public boolean isConfigured(String workspaceId) {
        return activeSettings(workspaceId).isPresent();
    }

    public String testConnection(String workspaceId) {
        String reply = complete(workspaceId, "You are a connectivity check.", "Reply with the single word: OK");
        return reply == null ? "" : reply.trim();
    }

    /**
     * Simple system+user completion used by Intent Guard and Policy Copilot.
     */
    public String complete(String workspaceId, String system, String user) {
        ActiveSettings settings = activeSettings(workspaceId)
                .orElseThrow(() -> ApiException.badRequest("llm_not_configured",
                        "Add an LLM API key in Settings to use AI features."));
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system(system));
        messages.add(ChatMessage.user(user));
        ChatResult result = call(settings, messages, List.of());
        return result.content() == null ? "" : result.content();
    }

    /**
     * Tool-calling chat completion for the Playground agent loop.
     */
    public ChatResult chat(String workspaceId, List<ChatMessage> messages, List<ToolSpec> tools) {
        ActiveSettings settings = activeSettings(workspaceId)
                .orElseThrow(() -> ApiException.badRequest("llm_not_configured",
                        "Add an LLM API key in Settings to use the Playground with a live model. You can still use the scripted demo scenarios."));
        return call(settings, messages, tools == null ? List.of() : tools);
    }

    private ChatResult call(ActiveSettings settings, List<ChatMessage> messages, List<ToolSpec> tools) {
        try {
            if ("ANTHROPIC".equals(settings.provider())) {
                return callAnthropic(settings, messages, tools);
            }
            return callOpenAiCompatible(settings, messages, tools);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "llm_error",
                    "The LLM provider call failed: " + shortMessage(e.getMessage()));
        }
    }

    private ChatResult callOpenAiCompatible(ActiveSettings settings, List<ChatMessage> messages, List<ToolSpec> tools) {
        String defaultBase = "OPENCODE_GO".equals(settings.provider()) ? OPENCODE_GO_DEFAULT_BASE : OPENAI_DEFAULT_BASE;
        String base = settings.baseUrl() != null && !settings.baseUrl().isBlank()
                ? settings.baseUrl() : defaultBase;
        String url = base + (base.endsWith("/chat/completions") ? "" : "/chat/completions");

        List<Map<String, Object>> apiMessages = new ArrayList<>();
        for (ChatMessage m : messages) {
            Map<String, Object> msg = new LinkedHashMap<>();
            switch (m.role()) {
                case "system" -> {
                    msg.put("role", "system");
                    msg.put("content", m.content() == null ? "" : m.content());
                }
                case "assistant" -> {
                    msg.put("role", "assistant");
                    if (m.toolCalls() != null && !m.toolCalls().isEmpty()) {
                        if (m.content() != null && !m.content().isBlank()) {
                            msg.put("content", m.content());
                        }
                        List<Map<String, Object>> calls = new ArrayList<>();
                        for (ToolCall tc : m.toolCalls()) {
                            Map<String, Object> call = new LinkedHashMap<>();
                            call.put("id", tc.id());
                            call.put("type", "function");
                            Map<String, Object> fn = new LinkedHashMap<>();
                            fn.put("name", tc.name());
                            fn.put("arguments", tc.argumentsJson());
                            call.put("function", fn);
                            calls.add(call);
                        }
                        msg.put("tool_calls", calls);
                    } else {
                        msg.put("content", m.content() == null ? "" : m.content());
                    }
                }
                case "tool" -> {
                    msg.put("role", "tool");
                    msg.put("tool_call_id", m.toolCallId());
                    msg.put("content", m.content() == null ? "" : m.content());
                }
                default -> {
                    msg.put("role", "user");
                    msg.put("content", m.content() == null ? "" : m.content());
                }
            }
            apiMessages.add(msg);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", settings.model());
        body.put("messages", apiMessages);
        body.put("temperature", 0.1);
        if (!tools.isEmpty()) {
            List<Map<String, Object>> toolDefs = new ArrayList<>();
            for (ToolSpec spec : tools) {
                Map<String, Object> def = new LinkedHashMap<>();
                def.put("type", "function");
                Map<String, Object> fn = new LinkedHashMap<>();
                fn.put("name", spec.name());
                fn.put("description", spec.description());
                fn.put("parameters", spec.inputSchema());
                def.put("function", fn);
                toolDefs.add(def);
            }
            body.put("tools", toolDefs);
            body.put("tool_choice", "auto");
        }

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + settings.apiKey());
        if ("OPENCODE_GO".equals(settings.provider())) {
            // OpenCode Go requires a stable per-conversation session header. Auctora's key is workspace-scoped,
            // so derive a stable session id from the workspace id.
            headers.put("x-opencode-session", opencodeSessionId(settings.workspaceId()));
        }
        JsonNode json = postJson(url, headers, body);
        JsonNode choice = json.path("choices").path(0).path("message");
        String content = choice.path("content").isTextual() ? choice.path("content").asText() : null;
        List<ToolCall> calls = new ArrayList<>();
        JsonNode toolCalls = choice.path("tool_calls");
        if (toolCalls.isArray()) {
            for (JsonNode tc : toolCalls) {
                String id = tc.path("id").asText("call_" + Ids.uuid().substring(0, 8));
                JsonNode fn = tc.path("function");
                String name = fn.path("name").asText("");
                String args = fn.path("arguments").isTextual() ? fn.path("arguments").asText("{}") : "{}";
                calls.add(new ToolCall(id, name, args));
            }
        }
        return new ChatResult(content, calls);
    }

    private ChatResult callAnthropic(ActiveSettings settings, List<ChatMessage> messages, List<ToolSpec> tools) {
        String base = settings.baseUrl() != null && !settings.baseUrl().isBlank()
                ? settings.baseUrl() : ANTHROPIC_DEFAULT_BASE;
        String url = base + (base.endsWith("/v1/messages") ? "" : "/v1/messages");

        StringBuilder system = new StringBuilder();
        List<Map<String, Object>> apiMessages = new ArrayList<>();
        for (ChatMessage m : messages) {
            switch (m.role()) {
                case "system" -> {
                    if (m.content() != null && !m.content().isBlank()) {
                        if (!system.isEmpty()) {
                            system.append("\n\n");
                        }
                        system.append(m.content());
                    }
                }
                case "assistant" -> {
                    List<Map<String, Object>> blocks = new ArrayList<>();
                    if (m.content() != null && !m.content().isBlank()) {
                        Map<String, Object> text = new LinkedHashMap<>();
                        text.put("type", "text");
                        text.put("text", m.content());
                        blocks.add(text);
                    }
                    if (m.toolCalls() != null) {
                        for (ToolCall tc : m.toolCalls()) {
                            Map<String, Object> use = new LinkedHashMap<>();
                            use.put("type", "tool_use");
                            use.put("id", tc.id());
                            use.put("name", tc.name());
                            use.put("input", parseObject(tc.argumentsJson()));
                            blocks.add(use);
                        }
                    }
                    if (blocks.isEmpty()) {
                        Map<String, Object> text = new LinkedHashMap<>();
                        text.put("type", "text");
                        text.put("text", " ");
                        blocks.add(text);
                    }
                    Map<String, Object> msg = new LinkedHashMap<>();
                    msg.put("role", "assistant");
                    msg.put("content", blocks);
                    apiMessages.add(msg);
                }
                case "tool" -> {
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("type", "tool_result");
                    result.put("tool_use_id", m.toolCallId());
                    result.put("content", m.content() == null ? "" : m.content());
                    List<Map<String, Object>> blocks = List.of(result);
                    // Merge consecutive tool results into a single user message.
                    if (!apiMessages.isEmpty() && "user".equals(apiMessages.get(apiMessages.size() - 1).get("role"))
                            && apiMessages.get(apiMessages.size() - 1).containsKey("_toolResults")) {
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> existing = (List<Map<String, Object>>) apiMessages.get(apiMessages.size() - 1).get("content");
                        existing.add(result);
                    } else {
                        Map<String, Object> msg = new LinkedHashMap<>();
                        msg.put("role", "user");
                        msg.put("content", new ArrayList<>(blocks));
                        msg.put("_toolResults", true);
                        apiMessages.add(msg);
                    }
                }
                default -> {
                    Map<String, Object> msg = new LinkedHashMap<>();
                    msg.put("role", "user");
                    msg.put("content", m.content() == null ? "" : m.content());
                    apiMessages.add(msg);
                }
            }
        }
        // Remove the internal marker before sending.
        for (Map<String, Object> msg : apiMessages) {
            msg.remove("_toolResults");
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", settings.model());
        body.put("max_tokens", 1400);
        if (!system.isEmpty()) {
            body.put("system", system.toString());
        }
        body.put("messages", apiMessages);
        if (!tools.isEmpty()) {
            List<Map<String, Object>> toolDefs = new ArrayList<>();
            for (ToolSpec spec : tools) {
                Map<String, Object> def = new LinkedHashMap<>();
                def.put("name", spec.name());
                def.put("description", spec.description());
                def.put("input_schema", spec.inputSchema());
                toolDefs.add(def);
            }
            body.put("tools", toolDefs);
        }

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-api-key", settings.apiKey());
        headers.put("anthropic-version", "2023-06-01");
        JsonNode json = postJson(url, headers, body);
        StringBuilder text = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        JsonNode content = json.path("content");
        if (content.isArray()) {
            for (JsonNode block : content) {
                String type = block.path("type").asText();
                if ("text".equals(type)) {
                    text.append(block.path("text").asText(""));
                } else if ("tool_use".equals(type)) {
                    String id = block.path("id").asText("toolu_" + Ids.uuid().substring(0, 8));
                    String name = block.path("name").asText("");
                    String args;
                    try {
                        args = mapper.writeValueAsString(block.path("input"));
                    } catch (JsonProcessingException e) {
                        args = "{}";
                    }
                    calls.add(new ToolCall(id, name, args));
                }
            }
        }
        return new ChatResult(text.isEmpty() ? null : text.toString(), calls);
    }

    private static String opencodeSessionId(String workspaceId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(("auctora:opencode-go:" + workspaceId).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder("ses_auctora_");
            for (int i = 0; i < 12; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode postJson(String url, Map<String, String> headers, Map<String, Object> body) {
        String payload;
        try {
            payload = mapper.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        try {
            String response = restClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .headers(h -> headers.forEach(h::set))
                    .body(payload)
                    .exchange((req, res) -> {
                        String responseBody = new String(res.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                        if (res.getStatusCode().isError()) {
                            throw new ProviderHttpException(res.getStatusCode().value(), responseBody);
                        }
                        return responseBody;
                    });
            return mapper.readTree(response);
        } catch (ProviderHttpException e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "llm_provider_error",
                    "LLM provider returned HTTP " + e.status + ": " + sanitizeProviderError(e.body));
        } catch (RestClientException e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "llm_provider_error",
                    "Could not reach the LLM provider: " + shortMessage(e.getMessage()));
        } catch (JsonProcessingException e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "llm_provider_error", "LLM provider returned invalid JSON.");
        }
    }

    private String sanitizeProviderError(String body) {
        if (body == null) {
            return "no response body";
        }
        String cleaned = body.replaceAll("\\s+", " ").trim();
        return cleaned.length() > 280 ? cleaned.substring(0, 280) + "…" : cleaned;
    }

    private String shortMessage(String message) {
        if (message == null) {
            return "unknown error";
        }
        String cleaned = message.replaceAll("\\s+", " ").trim();
        return cleaned.length() > 200 ? cleaned.substring(0, 200) + "…" : cleaned;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseObject(String json) {
        try {
            return mapper.readValue(json == null || json.isBlank() ? "{}" : json, Map.class);
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }

    private static final class ProviderHttpException extends RuntimeException {
        final int status;
        final String body;

        ProviderHttpException(int status, String body) {
            super("HTTP " + status);
            this.status = status;
            this.body = body;
        }
    }

    public record Row(String workspaceId, String provider, String model, String baseUrl, String apiKeyCiphertext,
                      OffsetDateTime updatedAt, String updatedBy) {
    }

    public record ActiveSettings(String workspaceId, String provider, String model, String baseUrl, String apiKey) {
    }

    public record SettingsView(String provider, String model, String baseUrl, boolean configured, String keyHint,
                               OffsetDateTime updatedAt) {
    }

    public record ToolCall(String id, String name, String argumentsJson) {
    }

    public record ToolSpec(String name, String description, Map<String, Object> inputSchema) {
    }

    public record ChatMessage(String role, String content, List<ToolCall> toolCalls, String toolCallId, String name) {
        public static ChatMessage system(String content) {
            return new ChatMessage("system", content, null, null, null);
        }

        public static ChatMessage user(String content) {
            return new ChatMessage("user", content, null, null, null);
        }

        public static ChatMessage assistant(String content, List<ToolCall> toolCalls) {
            return new ChatMessage("assistant", content, toolCalls, null, null);
        }

        public static ChatMessage tool(String toolCallId, String name, String content) {
            return new ChatMessage("tool", content, null, toolCallId, name);
        }
    }

    public record ChatResult(String content, List<ToolCall> toolCalls) {
    }
}
