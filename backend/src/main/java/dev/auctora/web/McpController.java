package dev.auctora.web;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.auctora.common.ApiException;
import dev.auctora.service.ActionService;
import dev.auctora.service.ToolService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * MCP ingress (Streamable HTTP, JSON responses). External MCP clients call initialize, tools/list
 * and tools/call with an Auctora agent bearer token. Every tools/call runs through the gateway
 * pipeline, so policy, limits, Intent Guard and approvals apply identically to REST.
 */
@RestController
@RequestMapping("/gateway")
public class McpController {
    private static final String SERVER_VERSION = "0.1.0";
    private static final String DEFAULT_PROTOCOL = "2025-03-26";
    private final ActionService actionService;
    private final ToolService toolService;
    private final ObjectMapper mapper;

    public McpController(ActionService actionService, ToolService toolService, ObjectMapper mapper) {
        this.actionService = actionService;
        this.toolService = toolService;
        this.mapper = mapper;
    }

    @PostMapping(value = "/mcp", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> mcp(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                                        @RequestBody(required = false) JsonNode body) {
        ActionService.GatewayClaims claims;
        try {
            String token = bearer(authorization);
            claims = actionService.verifyAgentToken(token);
        } catch (ApiException e) {
            JsonNode id = body != null && body.isObject() ? body.get("id") : null;
            return ResponseEntity.status(e.getStatus())
                    .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"auctora\"")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(error(id, -32001, e.getMessage()));
        }
        if (body == null || body.isNull()) {
            return ResponseEntity.badRequest().body(error(null, -32600, "Invalid Request"));
        }
        if (body.isArray()) {
            ArrayNode responses = mapper.createArrayNode();
            for (JsonNode item : body) {
                JsonNode response = handle(claims, item);
                if (response != null) {
                    responses.add(response);
                }
            }
            if (responses.isEmpty()) {
                return ResponseEntity.status(HttpStatus.ACCEPTED).build();
            }
            return ResponseEntity.ok(responses);
        }
        JsonNode response = handle(claims, body);
        if (response == null) {
            return ResponseEntity.status(HttpStatus.ACCEPTED).build();
        }
        return ResponseEntity.ok(response);
    }

    @GetMapping("/mcp")
    public ResponseEntity<JsonNode> mcpGet() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .header(HttpHeaders.ALLOW, "POST")
                .contentType(MediaType.APPLICATION_JSON)
                .body(error(null, -32000, "Use POST for MCP Streamable HTTP requests."));
    }

    private JsonNode handle(ActionService.GatewayClaims claims, JsonNode request) {
        if (request == null || !request.isObject()) {
            return error(null, -32600, "Invalid Request");
        }
        JsonNode id = request.get("id");
        String method = request.path("method").asText("");
        JsonNode params = request.path("params");

        // JSON-RPC notifications (no id) are acknowledged with 202 and no body.
        if (id == null || id.isNull() || method.startsWith("notifications/")) {
            return null;
        }
        return switch (method) {
            case "initialize" -> success(id, initializeResult(params));
            case "ping" -> success(id, mapper.createObjectNode());
            case "tools/list" -> success(id, toolsList(claims));
            case "tools/call" -> toolsCall(claims, id, params);
            case "resources/list" -> {
                ObjectNode result = mapper.createObjectNode();
                result.set("resources", mapper.createArrayNode());
                yield success(id, result);
            }
            case "prompts/list" -> {
                ObjectNode result = mapper.createObjectNode();
                result.set("prompts", mapper.createArrayNode());
                yield success(id, result);
            }
            default -> error(id, -32601, "Method not found: " + method);
        };
    }

    private ObjectNode initializeResult(JsonNode params) {
        ObjectNode result = mapper.createObjectNode();
        String requested = params.path("protocolVersion").asText(DEFAULT_PROTOCOL);
        result.put("protocolVersion", requested.isBlank() ? DEFAULT_PROTOCOL : requested);
        ObjectNode capabilities = result.putObject("capabilities");
        ObjectNode tools = capabilities.putObject("tools");
        tools.put("listChanged", false);
        ObjectNode serverInfo = result.putObject("serverInfo");
        serverInfo.put("name", "auctora");
        serverInfo.put("title", "Auctora Gateway");
        serverInfo.put("version", SERVER_VERSION);
        result.put("instructions", "Every tool call is an agent action enforced by Auctora: deterministic policy, daily limits, Intent Guard and human approvals. Actions that need approval return an approval_id; the tool is executed once an admin decides.");
        return result;
    }

    private ObjectNode toolsList(ActionService.GatewayClaims claims) {
        ObjectNode result = mapper.createObjectNode();
        ArrayNode tools = result.putArray("tools");
        for (ToolService.ToolView tool : toolService.list(claims.workspaceId())) {
            if (!tool.enabled()) {
                continue;
            }
            ObjectNode item = tools.addObject();
            item.put("name", tool.name());
            item.put("title", tool.title());
            item.put("description", tool.description());
            item.set("inputSchema", tool.inputSchema());
            ObjectNode annotations = item.putObject("annotations");
            annotations.put("readOnlyHint", "READ".equals(tool.category()));
            annotations.put("destructiveHint", "WRITE".equals(tool.category()));
        }
        return result;
    }

    private JsonNode toolsCall(ActionService.GatewayClaims claims, JsonNode id, JsonNode params) {
        String name = params.path("name").asText("");
        if (name.isBlank()) {
            return error(id, -32602, "params.name is required");
        }
        Map<String, Object> args;
        JsonNode arguments = params.get("arguments");
        if (arguments == null || arguments.isNull()) {
            args = Map.of();
        } else if (arguments.isObject()) {
            args = mapper.convertValue(arguments, new TypeReference<Map<String, Object>>() {
            });
        } else {
            return error(id, -32602, "params.arguments must be an object");
        }
        try {
            ActionService.ActionOutcome outcome = actionService.execute(claims, name, args, false);
            ObjectNode result = mapper.createObjectNode();
            ObjectNode structured = mapper.createObjectNode();
            String text;
            boolean isError;
            switch (outcome.decision()) {
                case "ALLOW" -> {
                    text = toJson(outcome.result());
                    structured.put("decision", "allow");
                    structured.set("result", mapper.valueToTree(outcome.result()));
                    structured.put("receiptId", outcome.receiptId());
                    structured.put("tool", outcome.tool());
                    isError = false;
                }
                case "ASK" -> {
                    text = "Approval required before this action can run. approval_id=" + outcome.approvalId()
                            + ". " + (outcome.reason() == null ? "" : outcome.reason())
                            + " An admin must approve or deny it in Auctora; the action is re-validated and executed once on approval.";
                    structured.put("decision", "ask");
                    structured.put("approvalId", outcome.approvalId());
                    structured.put("tool", outcome.tool());
                    structured.put("reason", outcome.reason());
                    if (outcome.approvalExpiresAt() != null) {
                        structured.put("expiresAt", outcome.approvalExpiresAt().toString());
                    }
                    structured.put("receiptId", outcome.receiptId());
                    isError = true;
                }
                default -> {
                    text = "Denied by Auctora: " + outcome.reason();
                    structured.put("decision", "deny");
                    structured.put("reason", outcome.reason());
                    structured.put("tool", outcome.tool());
                    structured.put("ruleName", outcome.ruleName());
                    structured.put("receiptId", outcome.receiptId());
                    isError = true;
                }
            }
            ArrayNode content = result.putArray("content");
            ObjectNode block = content.addObject();
            block.put("type", "text");
            block.put("text", text);
            result.put("isError", isError);
            result.set("structuredContent", structured);
            return success(id, result);
        } catch (ApiException e) {
            ObjectNode result = mapper.createObjectNode();
            ArrayNode content = result.putArray("content");
            ObjectNode block = content.addObject();
            block.put("type", "text");
            block.put("text", e.getMessage());
            result.put("isError", true);
            ObjectNode structured = result.putObject("structuredContent");
            structured.put("decision", "error");
            structured.put("error", e.getCode());
            structured.put("message", e.getMessage());
            return success(id, result);
        }
    }

    private ObjectNode success(JsonNode id, JsonNode result) {
        ObjectNode response = mapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", id == null ? mapper.nullNode() : id);
        response.set("result", result);
        return response;
    }

    private ObjectNode error(JsonNode id, int code, String message) {
        ObjectNode response = mapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", id == null ? mapper.nullNode() : id);
        ObjectNode err = response.putObject("error");
        err.put("code", code);
        err.put("message", message);
        return response;
    }

    private String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{\"error\":\"serialization_failed\"}";
        }
    }

    private static String bearer(String header) {
        if (header == null || !header.startsWith("Bearer ")) {
            throw ApiException.unauthorized("missing_token", "Provide an Authorization: Bearer <agent token> header.");
        }
        String token = header.substring(7).trim();
        if (token.isEmpty()) {
            throw ApiException.unauthorized("missing_token", "Provide an Authorization: Bearer <agent token> header.");
        }
        return token;
    }
}
