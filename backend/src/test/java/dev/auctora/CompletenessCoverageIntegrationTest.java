package dev.auctora;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.auctora.common.Ids;
import dev.auctora.config.AppProperties;
import dev.auctora.config.InstanceSettingsService;
import dev.auctora.service.AuditService;
import dev.auctora.service.CryptoService;
import dev.auctora.service.OidcSettingsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** Closes coverage gaps identified in the M1–M4 feature-completeness audit. */
class CompletenessCoverageIntegrationTest extends ApiTestSupport {

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private AuditService auditService;

    @Autowired
    private AppProperties appProperties;

    @Autowired
    private CryptoService crypto;

    @Test
    void sseEndpointRequiresMembershipAndAuditLogsPublishToEventBus() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        Tenant other = signupBlank();

        Res sse = getAccept("/api/workspaces/" + ws + "/events", "text/event-stream", tenant.token());
        assertThat(sse.status()).as(sse.raw()).isEqualTo(200);
        assertThat(sse.raw()).contains("event:ready").contains("connected");
        assertThat(getAccept("/api/workspaces/" + other.workspaceId() + "/events",
                "text/event-stream", tenant.token()).status()).isEqualTo(404);
        assertThat(getAccept("/api/workspaces/" + ws + "/events", "text/event-stream", null).status())
                .isEqualTo(401);

        auditService.log(ws, "audit.sse_probe", Map.of("probe", true));
        List<String> events = jdbc.sql("SELECT event FROM workspace_events WHERE workspace_id = :ws ORDER BY id DESC LIMIT 5")
                .param("ws", ws).query(String.class).list();
        assertThat(events).contains("audit.appended");
        String payload = jdbc.sql("SELECT payload FROM workspace_events WHERE workspace_id = :ws AND event = 'audit.appended' ORDER BY id DESC LIMIT 1")
                .param("ws", ws).query(String.class).single();
        assertThat(payload).contains("audit.sse_probe");
    }

    @Test
    void customToolHttpMethodsAndGuardsWorkThroughGateway() throws IOException {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        String credentialValue = "ext_super_secret_123456";
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<String> uri = new AtomicReference<>();
        AtomicReference<String> auth = new AtomicReference<>();

        HttpServer endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext("/v1/orders", exchange -> {
            method.set(exchange.getRequestMethod());
            uri.set(exchange.getRequestURI().toString());
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            boolean fail = "POST".equals(exchange.getRequestMethod());
            exchange.getRequestBody().readAllBytes();
            byte[] response = (fail
                    ? "{\"error\":\"bad key: " + credentialValue + "\"}"
                    : "{\"found\":true,\"orderId\":\"1042\"}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(fail ? 500 : 200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        endpoint.start();
        try {
            String base = "http://localhost:" + endpoint.getAddress().getPort();
            Res cred = post("/api/workspaces/" + ws + "/credentials",
                    map("name", "External", "kind", "API_KEY", "value", credentialValue), tenant.token());
            String credentialId = cred.text("id");

            Map<String, Object> common = map("category", "READ", "riskLevel", "LOW",
                    "inputSchema", map("type", "object", "required", List.of("orderId"),
                            "properties", map("orderId", map("type", "string"))),
                    "credentialId", credentialId, "enabled", true);
            Res getTool = post("/api/workspaces/" + ws + "/tools", with(common,
                    "name", "orders.get", "title", "Get order", "description", "GET lookup",
                    "targetUrl", base + "/v1/orders", "httpMethod", "GET"), tenant.token());
            assertThat(getTool.status()).as(getTool.raw()).isEqualTo(200);
            String getToolId = getTool.text("id");

            Res postTool = post("/api/workspaces/" + ws + "/tools", with(common,
                    "name", "orders.write", "title", "Write order", "description", "POST lookup",
                    "targetUrl", base + "/v1/orders", "httpMethod", "POST"), tenant.token());
            assertThat(postTool.status()).as(postTool.raw()).isEqualTo(200);

            // Allow both tools in the active policy.
            assertThat(put("/api/workspaces/" + ws + "/policy", map("name", "Custom",
                    "requireIntentCheck", false, "maxActionsPerDay", 500, "maxDailyAmount", 500,
                    "rules", List.of(map("id", "r1", "name", "Allow", "effect", "ALLOW",
                            "tools", List.of("orders.get", "orders.write"), "conditions", List.of()))),
                    tenant.token()).status()).isEqualTo(200);

            AgentCredentials agent = rotateAgentSecret(tenant);
            String token = agentToken(agent, "Look up order 1042");

            Res ok = gateway(token, "orders.get", map("orderId", "1042"));
            assertThat(ok.status()).as(ok.raw()).isEqualTo(200);
            assertThat(ok.body().path("result").path("found").asBoolean()).isTrue();
            assertThat(method.get()).isEqualTo("GET");
            assertThat(uri.get()).isEqualTo("/v1/orders?orderId=1042");
            assertThat(auth.get()).isEqualTo("Bearer " + credentialValue);

            Res failed = gateway(token, "orders.write", map("orderId", "1042"));
            assertThat(failed.status()).as(failed.raw()).isEqualTo(400);
            assertThat(failed.text("error")).isEqualTo("tool_execution_error");
            assertThat(failed.raw()).doesNotContain(credentialValue);
            assertThat(get("/api/workspaces/" + ws + "/audit?limit=100", tenant.token()).raw())
                    .doesNotContain(credentialValue).contains("action.failed");

            // Argument validation and built-in immutability / enable toggle.
            assertThat(gateway(token, "orders.get", map("orderId", 12345)).status()).isEqualTo(400);
            var builtin = get("/api/workspaces/" + ws + "/tools", tenant.token()).body();
            String builtinId = null;
            for (var t : builtin) {
                if ("billing.get_order".equals(t.path("name").asText())) builtinId = t.path("id").asText();
            }
            assertThat(builtinId).isNotNull();
            assertThat(put("/api/workspaces/" + ws + "/tools/" + builtinId,
                    with(common, "name", "billing.get_order", "title", "x", "targetUrl", base), tenant.token())
                    .status()).isEqualTo(400);
            assertThat(patch("/api/workspaces/" + ws + "/tools/" + getToolId, map("enabled", false), tenant.token())
                    .status()).isEqualTo(200);
            assertThat(gateway(token, "orders.get", map("orderId", "1042")).status()).isEqualTo(403);
        } finally {
            endpoint.stop(0);
        }
    }

    @Test
    void memberCannotMutateDemoAndTeamValidationIsEnforced() {
        Tenant owner = signupBlank();
        String ws = owner.workspaceId();
        jdbc.sql("UPDATE memberships SET role = 'OWNER' WHERE workspace_id = :ws AND user_id = :user")
                .param("ws", ws).param("user", owner.userId()).update();

        String memberEmail = "member-" + Ids.uuid().substring(0, 8) + "@example.com";
        Res invited = post("/api/workspaces/" + ws + "/team/members",
                map("email", memberEmail, "role", "MEMBER"), owner.token());
        assertThat(invited.status()).as(invited.raw()).isEqualTo(200);
        String memberToken = post("/api/auth/login",
                map("email", memberEmail, "password", invited.text("generatedPassword")), null).text("token");

        assertThat(post("/api/workspaces/" + ws + "/demo/reset", null, memberToken).status()).isEqualTo(403);
        assertThat(delete("/api/workspaces/" + ws + "/demo", memberToken).status()).isEqualTo(403);
        assertThat(post("/api/workspaces/" + ws + "/tools", map("name", "x"), memberToken).status()).isEqualTo(403);
        assertThat(post("/api/workspaces/" + ws + "/demo/reset", null, owner.token()).status()).isEqualTo(200);

        // Team input validation and duplicate-member / last-OWNER guards.
        assertThat(post("/api/workspaces/" + ws + "/team/members",
                map("email", "not-an-email", "role", "ADMIN"), owner.token()).status()).isEqualTo(400);
        String newEmail = "new-" + Ids.uuid().substring(0, 8) + "@example.com";
        assertThat(post("/api/workspaces/" + ws + "/team/members",
                map("email", newEmail, "role", "ADMIN", "password", "short"), owner.token()).status())
                .isEqualTo(400);
        assertThat(post("/api/workspaces/" + ws + "/team/members",
                map("email", memberEmail, "role", "ADMIN"), owner.token()).status()).isEqualTo(409);

        String secondEmail = "owner2-" + Ids.uuid().substring(0, 8) + "@example.com";
        Res second = post("/api/auth/signup",
                map("name", "Second", "email", secondEmail, "password", "correct-horse-42"), null);
        String secondUserId = second.body().path("user").path("id").asText();
        assertThat(post("/api/workspaces/" + ws + "/team/members",
                map("email", secondEmail, "role", "OWNER"), owner.token()).status()).isEqualTo(200);
        assertThat(delete("/api/workspaces/" + ws + "/team/members/" + secondUserId, owner.token()).status())
                .isEqualTo(200);
        assertThat(delete("/api/workspaces/" + ws + "/team/members/" + owner.userId(), owner.token()).status())
                .isEqualTo(409);
    }

    @Test
    void instanceAndOidcSettingsPropagateAcrossServiceInstancesWithoutCache() {
        Tenant tenant = signupBlank();
        String ws = tenant.workspaceId();
        jdbc.sql("UPDATE memberships SET role = 'OWNER' WHERE workspace_id = :ws AND user_id = :user")
                .param("ws", ws).param("user", tenant.userId()).update();

        try {
            assertThat(put("/api/settings", map("tokenTtlSeconds", 333), tenant.token()).status()).isEqualTo(200);
            InstanceSettingsService replica = new InstanceSettingsService(jdbc, mapper, appProperties);
            assertThat(replica.get().tokenTtlSeconds()).isEqualTo(333);

            assertThat(put("/api/oidc/settings", map("enabled", true, "issuerUri", "ftp://bad",
                    "clientId", "cid", "clientSecret", "secret"), tenant.token()).status()).isEqualTo(400);
            Res oidc = put("/api/oidc/settings", map("enabled", true, "issuerUri", "https://idp.example.com",
                    "clientId", "cid-test", "clientSecret", "secret-test"), tenant.token());
            assertThat(oidc.status()).as(oidc.raw()).isEqualTo(200);
            OidcSettingsService oidcReplica = new OidcSettingsService(jdbc, crypto, mapper);
            assertThat(oidcReplica.get().settings().clientId()).isEqualTo("cid-test");
            assertThat(oidcReplica.get().clientSecret()).isEqualTo("secret-test");
            String ciphertext = jdbc.sql("SELECT config FROM oidc_settings WHERE id = 'default'")
                    .query(String.class).single();
            assertThat(ciphertext).doesNotContain("secret-test");
        } finally {
            jdbc.sql("DELETE FROM instance_settings").update();
            jdbc.sql("DELETE FROM oidc_settings").update();
        }
    }

    @Test
    void auditLookupTypeFilterAndApprovalExpiryAreAudited() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        Res audit = get("/api/workspaces/" + ws + "/audit?limit=100", tenant.token());
        assertThat(audit.status()).isEqualTo(200);
        String eventId = audit.body().get(0).path("id").asText();
        String eventType = audit.body().get(0).path("type").asText();
        assertThat(get("/api/workspaces/" + ws + "/audit/" + eventId, tenant.token()).text("id"))
                .isEqualTo(eventId);
        Res filtered = get("/api/workspaces/" + ws + "/audit?limit=100&type=" + eventType, tenant.token());
        assertThat(filtered.body().size()).isGreaterThan(0);
        for (var e : filtered.body()) {
            assertThat(e.path("type").asText()).isEqualTo(eventType);
        }

        AgentCredentials agent = rotateAgentSecret(tenant);
        String token = agentToken(agent, "Refund $250 for order 1042");
        Res ask = gateway(token, "billing.issue_refund", refundArgs(250));
        assertThat(ask.status()).as(ask.raw()).isEqualTo(202);
        String approvalId = ask.text("approvalId");
        jdbc.sql("UPDATE approval_requests SET expires_at = :past WHERE workspace_id = :ws AND id = :id")
                .param("past", Ids.now().minusMinutes(5)).param("ws", ws).param("id", approvalId).update();
        assertThat(post("/api/workspaces/" + ws + "/approvals/" + approvalId + "/approve",
                map("note", "too late"), tenant.token()).status()).isEqualTo(409);
        assertThat(get("/api/workspaces/" + ws + "/audit?limit=100", tenant.token()).raw())
                .contains("expired before a decision");
    }

    private static Map<String, Object> with(Map<String, Object> base, Object... kv) {
        Map<String, Object> copy = new java.util.LinkedHashMap<>(base);
        for (int i = 0; i < kv.length; i += 2) {
            copy.put((String) kv[i], kv[i + 1]);
        }
        return copy;
    }
}
