package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class McpProtocolIntegrationTest extends ApiTestSupport {

    private static Map<String, Object> rpc(Object id, String method, Object params) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jsonrpc", "2.0");
        if (id != null) {
            out.put("id", id);
        }
        out.put("method", method);
        if (params != null) {
            out.put("params", params);
        }
        return out;
    }

    @Test
    void mcpSessionSupportsInitializeListAndToolCalls() {
        Tenant tenant = signup();
        AgentCredentials creds = rotateAgentSecret(tenant);
        String token = agentToken(creds, "Refund $30 for order 1042 because the item arrived scratched.");
        String ws = tenant.workspaceId();

        Res init = mcp(token, rpc(1, "initialize", map(
                "protocolVersion", "2025-03-26",
                "capabilities", Map.of(),
                "clientInfo", map("name", "junit", "version", "1.0"))));
        assertThat(init.status()).isEqualTo(200);
        assertThat(init.text("jsonrpc")).isEqualTo("2.0");
        assertThat(init.body().path("id").asInt()).isEqualTo(1);
        assertThat(init.body().path("result").path("serverInfo").path("name").asText()).isEqualTo("auctora");
        assertThat(init.body().path("result").path("protocolVersion").asText()).isEqualTo("2025-03-26");
        assertThat(init.body().path("result").path("capabilities").path("tools").path("listChanged").asBoolean()).isFalse();

        // Notifications have no id and are acknowledged with 202 + empty body.
        Res noted = mcp(token, rpc(null, "notifications/initialized", null));
        assertThat(noted.status()).isEqualTo(202);
        assertThat(noted.raw()).isBlank();

        Res ping = mcp(token, rpc(99, "ping", null));
        assertThat(ping.status()).isEqualTo(200);
        assertThat(ping.body().path("result").isObject()).isTrue();

        Res list = mcp(token, rpc(2, "tools/list", Map.of()));
        assertThat(list.status()).isEqualTo(200);
        JsonNode tools = list.body().path("result").path("tools");
        assertThat(tools).hasSize(4);
        JsonNode refund = null;
        for (JsonNode t : tools) {
            if (t.path("name").asText().equals("billing.issue_refund")) {
                refund = t;
            }
        }
        assertThat(refund).isNotNull();
        assertThat(refund.path("inputSchema").path("required").toString()).contains("amount");
        assertThat(refund.path("annotations").path("destructiveHint").asBoolean()).isTrue();
        // The schema never advertises credentials: brokering is server-side.
        assertThat(list.raw()).doesNotContain("demo_billing_").doesNotContain("clientSecret");

        // ALLOW -> structured result + receipt, no tool error.
        Res allow = mcp(token, rpc(3, "tools/call", map("name", "billing.get_order", "arguments", map("orderId", "1042"))));
        assertThat(allow.status()).isEqualTo(200);
        assertThat(allow.body().path("result").path("isError").asBoolean()).isFalse();
        JsonNode allowStructured = allow.body().path("result").path("structuredContent");
        assertThat(allowStructured.path("decision").asText()).isEqualTo("allow");
        assertThat(allowStructured.path("receiptId").asText()).isNotBlank();
        assertThat(allowStructured.path("result").path("found").asBoolean()).isTrue();

        // DENY -> reported as a tool error that the model can read, with the rule name.
        Res deny = mcp(token, rpc(4, "tools/call",
                map("name", "billing.issue_refund", "arguments", map("orderId", "1042", "amount", 5000))));
        assertThat(deny.status()).isEqualTo(200);
        assertThat(deny.body().path("result").path("isError").asBoolean()).isTrue();
        JsonNode denyStructured = deny.body().path("result").path("structuredContent");
        assertThat(denyStructured.path("decision").asText()).isEqualTo("deny");
        assertThat(denyStructured.path("ruleName").asText()).isEqualTo("Refund over $500 is blocked");
        assertThat(deny.body().path("result").path("content").get(0).path("text").asText()).contains("Denied by Auctora");

        // ASK -> tool error carrying the approval id the caller can hand to a human.
        Res ask = mcp(token, rpc(5, "tools/call",
                map("name", "billing.issue_refund", "arguments", map("orderId", "1042", "amount", 250))));
        assertThat(ask.status()).isEqualTo(200);
        assertThat(ask.body().path("result").path("isError").asBoolean()).isTrue();
        JsonNode askStructured = ask.body().path("result").path("structuredContent");
        assertThat(askStructured.path("decision").asText()).isEqualTo("ask");
        String approvalId = askStructured.path("approvalId").asText();
        assertThat(approvalId).isNotBlank();
        assertThat(ask.body().path("result").path("content").get(0).path("text").asText()).contains(approvalId);

        // Intent Guard escalation is visible through MCP too (policy allows $40, intent named $30).
        Res escalated = mcp(token, rpc(6, "tools/call",
                map("name", "billing.issue_refund", "arguments", map("orderId", "1042", "amount", 40, "reason", "mismatch"))));
        assertThat(escalated.status()).isEqualTo(200);
        assertThat(escalated.body().path("result").path("structuredContent").path("decision").asText()).isEqualTo("ask");

        // JSON-RPC level errors for unknown methods and malformed params.
        Res unknown = mcp(token, rpc(7, "does/not/exist", null));
        assertThat(unknown.status()).isEqualTo(200);
        assertThat(unknown.body().path("error").path("code").asInt()).isEqualTo(-32601);

        Res missingName = mcp(token, rpc(8, "tools/call", map("arguments", Map.of())));
        assertThat(missingName.status()).isEqualTo(200);
        assertThat(missingName.body().path("error").path("code").asInt()).isEqualTo(-32602);

        // resources/list and prompts/list are valid but empty.
        assertThat(mcp(token, rpc(10, "resources/list", Map.of())).body().path("result").path("resources")).isEmpty();
        assertThat(mcp(token, rpc(11, "prompts/list", Map.of())).body().path("result").path("prompts")).isEmpty();

        // Disabling a tool removes it from tools/list and rejects direct calls.
        Res toggled = patch("/api/workspaces/" + ws + "/tools/" + toolId(tenant, "billing.get_order"),
                map("enabled", false), tenant.token());
        assertThat(toggled.status()).isEqualTo(200);
        assertThat(toggled.body().path("enabled").asBoolean()).isFalse();

        Res listAfter = mcp(token, rpc(12, "tools/list", Map.of()));
        assertThat(listAfter.body().path("result").path("tools")).hasSize(3);
        assertThat(listAfter.raw()).doesNotContain("\"name\":\"billing.get_order\"");

        Res disabledCall = mcp(token, rpc(13, "tools/call",
                map("name", "billing.get_order", "arguments", map("orderId", "1042"))));
        assertThat(disabledCall.status()).isEqualTo(200);
        assertThat(disabledCall.body().path("result").path("isError").asBoolean()).isTrue();
        assertThat(disabledCall.body().path("result").path("structuredContent").path("decision").asText()).isEqualTo("deny");
        // The REST gateway rejects the same call with 403.
        assertThat(gateway(token, "billing.get_order", map("orderId", "1042")).status()).isEqualTo(403);
    }

    @Test
    void mcpRejectsMissingOrRevokedTokensWithWwwAuthenticate() {
        Res noAuth = mcp(null, rpc(1, "tools/list", Map.of()));
        assertThat(noAuth.status()).isEqualTo(401);
        assertThat(noAuth.body().path("error").path("message").asText()).containsIgnoringCase("bearer");

        Res garbage = mcp("not-a-token", rpc(1, "tools/list", Map.of()));
        assertThat(garbage.status()).isEqualTo(401);

        // A human session token is not accepted at the agent gateway.
        Tenant tenant = signup();
        assertThat(mcp(tenant.token(), rpc(1, "tools/list", Map.of())).status()).isEqualTo(401);

        // Disabling the agent revokes the token for MCP as well.
        AgentCredentials creds = rotateAgentSecret(tenant);
        String token = agentToken(creds, "Look up order 1042");
        assertThat(mcp(token, rpc(1, "tools/list", Map.of())).status()).isEqualTo(200);
        assertThat(post("/api/workspaces/" + tenant.workspaceId() + "/agents/" + creds.agentId() + "/disable",
                null, tenant.token()).status()).isEqualTo(200);
        Res revoked = mcp(token, rpc(1, "tools/list", Map.of()));
        assertThat(revoked.status()).isEqualTo(401);
        assertThat(revoked.body().path("error").path("message").asText()).contains("revoked");
    }

    private String toolId(Tenant tenant, String name) {
        Res tools = get("/api/workspaces/" + tenant.workspaceId() + "/tools", tenant.token());
        for (JsonNode t : tools.body()) {
            if (t.path("name").asText().equals(name)) {
                return t.path("id").asText();
            }
        }
        throw new AssertionError("Tool not found: " + name);
    }
}
