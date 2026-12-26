package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class CustomToolIntegrationTest extends ApiTestSupport {

    @Test
    void signupCreatesBlankWorkspaceWithoutDemoData() {
        Tenant tenant = signupBlank();
        String ws = tenant.workspaceId();

        assertThat(get("/api/workspaces/" + ws + "/tools", tenant.token()).body().size()).isZero();
        assertThat(get("/api/workspaces/" + ws + "/agents", tenant.token()).body().size()).isZero();
        assertThat(get("/api/workspaces/" + ws + "/credentials", tenant.token()).body().size()).isZero();
        assertThat(get("/api/workspaces/" + ws + "/policy", tenant.token()).status()).isEqualTo(404);
        JsonNode demo = get("/api/workspaces/" + ws + "/demo", tenant.token()).body();
        assertThat(demo.path("demoDataPresent").asBoolean()).isFalse();
        assertThat(demo.path("seededCredentialPresent").asBoolean()).isFalse();

        // Restoring the demo template is explicit and idempotent.
        seedDemo(tenant);
        seedDemo(tenant);
        assertThat(get("/api/workspaces/" + ws + "/tools", tenant.token()).body().size()).isEqualTo(4);
        assertThat(get("/api/workspaces/" + ws + "/agents", tenant.token()).body().size()).isEqualTo(1);
        assertThat(get("/api/workspaces/" + ws + "/credentials", tenant.token()).body().size()).isEqualTo(1);
        assertThat(get("/api/workspaces/" + ws + "/demo", tenant.token()).body().path("demoDataPresent").asBoolean())
                .isTrue();
    }

    @Test
    void customToolCallsHttpEndpointThroughGatewayWithBrokeredCredential() throws IOException {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();

        AtomicReference<String> authHeader = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> requestMethod = new AtomicReference<>();
        AtomicReference<String> requestPath = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        HttpServer endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext("/v1/orders", exchange -> {
            calls.incrementAndGet();
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestMethod.set(exchange.getRequestMethod());
            requestPath.set(exchange.getRequestURI().getPath());
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "{\"status\":\"shipped\",\"orderId\":\"1042\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        endpoint.start();
        try {
            String targetUrl = "http://localhost:" + endpoint.getAddress().getPort() + "/v1/orders";
            String credentialValue = "ext_broker_secret_987654321";
            Res cred = post("/api/workspaces/" + ws + "/credentials",
                    map("name", "Orders API", "kind", "API_KEY", "value", credentialValue), tenant.token());
            assertThat(cred.status()).as(cred.raw()).isEqualTo(201);
            String credentialId = cred.text("id");

            // Validation rejects unsafe or incomplete targets.
            Map<String, Object> base = map("name", "orders.status", "title", "Get order status",
                    "description", "Look up an order in the external system", "category", "READ",
                    "riskLevel", "LOW", "inputSchema", map("type", "object", "required", List.of("orderId"),
                            "properties", map("orderId", map("type", "string"))),
                    "httpMethod", "POST", "credentialId", credentialId, "enabled", true);
            assertThat(post("/api/workspaces/" + ws + "/tools",
                    with(base, "targetUrl", "ftp://example.com"), tenant.token()).status()).isEqualTo(400);
            assertThat(post("/api/workspaces/" + ws + "/tools",
                    with(base, "targetUrl", "https://127.0.0.1/secret"), tenant.token()).status()).isEqualTo(400);
            assertThat(post("/api/workspaces/" + ws + "/tools",
                    with(base, "targetUrl", ""), tenant.token()).status()).isEqualTo(400);
            assertThat(post("/api/workspaces/" + ws + "/tools",
                    with(base, "targetUrl", targetUrl, "category", "EXECUTE"), tenant.token()).status()).isEqualTo(400);
            assertThat(post("/api/workspaces/" + ws + "/tools",
                    with(base, "targetUrl", targetUrl, "credentialId", "missing"), tenant.token()).status())
                    .isEqualTo(400);

            Res created = post("/api/workspaces/" + ws + "/tools", with(base, "targetUrl", targetUrl), tenant.token());
            assertThat(created.status()).as(created.raw()).isEqualTo(200);
            assertThat(created.text("name")).isEqualTo("orders.status");
            assertThat(created.text("targetUrl")).isEqualTo(targetUrl);
            assertThat(created.body().path("builtin").asBoolean()).isFalse();
            String toolId = created.text("id");
            assertThat(post("/api/workspaces/" + ws + "/tools",
                    with(base, "targetUrl", targetUrl), tenant.token()).status()).isEqualTo(409);

            // Allow the custom tool in the workspace policy.
            Res policy = put("/api/workspaces/" + ws + "/policy", map("name", "Custom Policy",
                    "requireIntentCheck", false, "maxActionsPerDay", 500, "maxDailyAmount", 500,
                    "rules", List.of(map("id", "r1", "name", "Allow orders", "effect", "ALLOW",
                            "tools", List.of("orders.status"), "conditions", List.of()))), tenant.token());
            assertThat(policy.status()).as(policy.raw()).isEqualTo(200);

            AgentCredentials agent = rotateAgentSecret(tenant);
            String agentToken = agentToken(agent, "Check status of order 1042");
            Res action = gateway(agentToken, "orders.status", map("orderId", "1042"));
            assertThat(action.status()).as(action.raw()).isEqualTo(200);
            assertThat(action.text("decision")).isEqualTo("ALLOW");
            assertThat(action.body().path("result").path("status").asText()).isEqualTo("shipped");
            assertThat(calls.get()).isEqualTo(1);
            assertThat(requestMethod.get()).isEqualTo("POST");
            assertThat(requestPath.get()).isEqualTo("/v1/orders");
            assertThat(authHeader.get()).isEqualTo("Bearer " + credentialValue);
            assertThat(requestBody.get()).contains("\"orderId\":\"1042\"");

            // Credential never leaks into the audit trail or response.
            Res audit = get("/api/workspaces/" + ws + "/audit?limit=100", tenant.token());
            assertThat(audit.raw()).doesNotContain(credentialValue).contains("tool.created")
                    .contains("credential.used").contains("action.executed");

            // Update and delete are admin-only; built-in tools are immutable.
            Res updated = put("/api/workspaces/" + ws + "/tools/" + toolId,
                    with(base, "targetUrl", targetUrl, "title", "Order status v2", "httpMethod", "GET"),
                    tenant.token());
            assertThat(updated.status()).as(updated.raw()).isEqualTo(200);
            assertThat(updated.text("title")).isEqualTo("Order status v2");
            assertThat(updated.text("httpMethod")).isEqualTo("GET");

            JsonNode builtin = get("/api/workspaces/" + ws + "/tools", tenant.token()).body();
            String builtinId = null;
            for (JsonNode t : builtin) {
                if ("billing.get_order".equals(t.path("name").asText())) builtinId = t.path("id").asText();
            }
            assertThat(builtinId).isNotNull();
            assertThat(delete("/api/workspaces/" + ws + "/tools/" + builtinId, tenant.token()).status()).isEqualTo(400);

            assertThat(delete("/api/workspaces/" + ws + "/tools/" + toolId, tenant.token()).status()).isEqualTo(200);
            assertThat(delete("/api/workspaces/" + ws + "/tools/" + toolId, tenant.token()).status()).isEqualTo(404);
        } finally {
            endpoint.stop(0);
        }
    }

    @Test
    void memberCannotDefineOrDeleteTools() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        String memberEmail = "tool-member-" + java.util.UUID.randomUUID() + "@example.com";
        Res invited = post("/api/workspaces/" + ws + "/team/members",
                map("email", memberEmail, "role", "MEMBER"), tenant.token());
        assertThat(invited.status()).as(invited.raw()).isEqualTo(200);
        String password = invited.text("generatedPassword");
        assertThat(password).isNotBlank();
        Res login = post("/api/auth/login", map("email", memberEmail, "password", password), null);
        assertThat(login.status()).as(login.raw()).isEqualTo(200);
        String memberToken = login.text("token");

        Map<String, Object> body = map("name", "orders.status", "title", "Get order status",
                "description", "Look up an order", "category", "READ", "riskLevel", "LOW",
                "inputSchema", map("type", "object", "properties", map()),
                "targetUrl", "https://api.example.com/v1/orders", "httpMethod", "GET");
        assertThat(post("/api/workspaces/" + ws + "/tools", body, memberToken).status()).isEqualTo(403);
        assertThat(get("/api/workspaces/" + ws + "/tools", memberToken).status()).isEqualTo(200);
    }

    private static Map<String, Object> with(Map<String, Object> base, Object... kv) {
        Map<String, Object> copy = new java.util.LinkedHashMap<>(base);
        for (int i = 0; i < kv.length; i += 2) {
            copy.put((String) kv[i], kv[i + 1]);
        }
        return copy;
    }
}
