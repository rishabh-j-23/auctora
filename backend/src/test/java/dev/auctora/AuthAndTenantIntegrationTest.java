package dev.auctora;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import dev.auctora.service.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AuthAndTenantIntegrationTest extends ApiTestSupport {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JwtService jwtService;

    @Test
    void signupSeedsAWorkspaceAndReturnsAUsableToken() {
        Tenant tenant = signup();

        Res me = get("/api/me", tenant.token());
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.body().path("user").path("email").asText()).isEqualTo(tenant.email());
        assertThat(me.body().path("workspaces")).hasSize(1);

        Res overview = get("/api/workspaces/" + tenant.workspaceId() + "/overview", tenant.token());
        assertThat(overview.status()).isEqualTo(200);
        assertThat(overview.body().path("agentsTotal").asInt()).isEqualTo(1);
        assertThat(overview.body().path("agentsActive").asInt()).isEqualTo(1);
        assertThat(overview.body().path("toolsEnabled").asInt()).isEqualTo(4);
        assertThat(overview.body().path("policy").path("version").asInt()).isEqualTo(1);
        assertThat(overview.body().path("role").asText()).isIn("OWNER", "ADMIN");
        assertThat(overview.body().path("llmConfigured").asBoolean()).isFalse();

        Res agents = get("/api/workspaces/" + tenant.workspaceId() + "/agents", tenant.token());
        assertThat(agents.status()).isEqualTo(200);
        assertThat(agents.body()).hasSize(1);
        assertThat(agents.body().get(0).path("name").asText()).isEqualTo("Support Agent");
        assertThat(agents.body().get(0).path("status").asText()).isEqualTo("ACTIVE");
        // The plaintext secret is never returned by the list endpoint.
        assertThat(agents.raw()).doesNotContain("clientSecret");

        Res credentials = get("/api/workspaces/" + tenant.workspaceId() + "/credentials", tenant.token());
        assertThat(credentials.status()).isEqualTo(200);
        assertThat(credentials.body()).hasSize(1);
        assertThat(credentials.body().get(0).path("hint").asText()).contains("••••");
        assertThat(credentials.raw()).doesNotContain("value").doesNotContain("ciphertext");
    }

    @Test
    void loginValidatesCredentialsAndRejectsDuplicateEmails() {
        Tenant tenant = signup();

        Res duplicate = post("/api/auth/signup",
                map("name", "Copycat", "email", tenant.email(), "password", "correct-horse-42"), null);
        assertThat(duplicate.status()).isEqualTo(409);
        assertThat(duplicate.text("error")).isEqualTo("email_taken");

        Res wrong = post("/api/auth/login", map("email", tenant.email(), "password", "not-the-password"), null);
        assertThat(wrong.status()).isEqualTo(401);
        assertThat(wrong.text("error")).isEqualTo("invalid_credentials");

        Res ok = post("/api/auth/login", map("email", tenant.email(), "password", "correct-horse-42"), null);
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.text("token")).isNotBlank();
        assertThat(ok.text("activeWorkspaceId")).isEqualTo(tenant.workspaceId());

        Res shortPassword = post("/api/auth/signup",
                map("name", "Short", "email", "short-" + System.nanoTime() + "@example.com", "password", "short"), null);
        assertThat(shortPassword.status()).isEqualTo(400);
        assertThat(shortPassword.text("error")).isEqualTo("validation_error");
    }

    @Test
    void unauthenticatedRequestsAreRejected() {
        assertThat(get("/api/me", null).status()).isEqualTo(401);
        assertThat(get("/api/workspaces", null).status()).isEqualTo(401);
        assertThat(get("/api/workspaces/anything/overview", null).status()).isEqualTo(401);
        assertThat(post("/gateway/v1/actions", map("tool", "billing.get_order", "arguments", map("orderId", "1042")), null)
                .status()).isEqualTo(401);
        assertThat(mcp(null, map("jsonrpc", "2.0", "id", 1, "method", "tools/list")).status()).isEqualTo(401);
        assertThat(get("/api/me", "not-a-real-token").status()).isEqualTo(401);
    }

    @Test
    void resourceServerEnforcesTokenTypesAndStructuredAuthErrors() throws Exception {
        Tenant tenant = signup();
        AgentCredentials creds = rotateAgentSecret(tenant);
        String agentJwt = agentToken(creds, "Check order 1042");

        // Human API: the 401 keeps the app's JSON envelope, and agent tokens are rejected.
        Res noToken = get("/api/me", null);
        assertThat(noToken.status()).isEqualTo(401);
        assertThat(noToken.text("error")).isEqualTo("unauthorized");
        assertThat(get("/api/me", agentJwt).status()).isEqualTo(401);

        // Public endpoints ignore a stale Authorization header instead of failing authentication.
        Res loginWithStaleHeader = post("/api/auth/login",
                map("email", tenant.email(), "password", "correct-horse-42"), "not-a-real-token");
        assertThat(loginWithStaleHeader.status()).isEqualTo(200);
        Res exchangeWithStaleHeader = post("/api/v1/tokens",
                map("clientId", creds.clientId(), "clientSecret", creds.clientSecret(), "intent", "Check order 1042"),
                agentJwt);
        assertThat(exchangeWithStaleHeader.status()).isEqualTo(200);

        // Gateway: missing token -> missing_token; human sessions and garbage -> invalid_token.
        Res gatewayNoToken = post("/gateway/v1/actions",
                map("tool", "billing.get_order", "arguments", map("orderId", "1042")), null);
        assertThat(gatewayNoToken.status()).isEqualTo(401);
        assertThat(gatewayNoToken.text("error")).isEqualTo("missing_token");
        Res humanOnGateway = post("/gateway/v1/actions",
                map("tool", "billing.get_order", "arguments", map("orderId", "1042")), tenant.token());
        assertThat(humanOnGateway.status()).isEqualTo(401);
        assertThat(humanOnGateway.text("error")).isEqualTo("invalid_token");
        Res garbageOnGateway = post("/gateway/v1/actions",
                map("tool", "billing.get_order", "arguments", map("orderId", "1042")), "not-a-real-token");
        assertThat(garbageOnGateway.status()).isEqualTo(401);
        assertThat(garbageOnGateway.text("error")).isEqualTo("invalid_token");

        // An expired agent JWT (issued and expired in the past) is rejected by the resource server
        // before any database lookup and is reported with the gateway's token_expired code.
        Instant now = Instant.now();
        SignedJWT expired = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.HS256).type(JOSEObjectType.JWT).build(),
                new JWTClaimsSet.Builder()
                        .issuer(JwtService.ISSUER)
                        .subject(tenant.userId())
                        .claim("typ", JwtService.TYPE_AGENT)
                        .jwtID("jti-expired-" + System.nanoTime())
                        .issueTime(Date.from(now.minusSeconds(7200)))
                        .expirationTime(Date.from(now.minusSeconds(3600)))
                        .build());
        expired.sign(new MACSigner(jwtService.signingKey()));
        Res expiredOnGateway = gateway(expired.serialize(), "billing.get_order", map("orderId", "1042"));
        assertThat(expiredOnGateway.status()).isEqualTo(401);
        assertThat(expiredOnGateway.text("error")).isEqualTo("token_expired");

        // GET /gateway/mcp stays public and keeps answering 405 Method Not Allowed.
        assertThat(get("/gateway/mcp", null).status()).isEqualTo(405);

        // A valid agent token still passes both the resource server and the DB-backed checks.
        assertThat(gateway(agentJwt, "billing.get_order", map("orderId", "1042")).status()).isEqualTo(200);
    }

    @Test
    void workspacesAreStrictlyIsolatedBetweenTenants() {
        Tenant a = signup();
        Tenant b = signup();

        // Tenant B cannot read or mutate anything that belongs to tenant A.
        assertThat(get("/api/workspaces/" + a.workspaceId() + "/overview", b.token()).status()).isEqualTo(404);
        assertThat(get("/api/workspaces/" + a.workspaceId() + "/agents", b.token()).status()).isEqualTo(404);
        assertThat(get("/api/workspaces/" + a.workspaceId() + "/tools", b.token()).status()).isEqualTo(404);
        assertThat(get("/api/workspaces/" + a.workspaceId() + "/credentials", b.token()).status()).isEqualTo(404);
        assertThat(get("/api/workspaces/" + a.workspaceId() + "/policy", b.token()).status()).isEqualTo(404);
        assertThat(get("/api/workspaces/" + a.workspaceId() + "/audit", b.token()).status()).isEqualTo(404);
        assertThat(get("/api/workspaces/" + a.workspaceId() + "/approvals", b.token()).status()).isEqualTo(404);
        assertThat(patch("/api/workspaces/" + a.workspaceId(), map("name", "Hijacked"), b.token()).status()).isEqualTo(404);
        assertThat(post("/api/workspaces/" + a.workspaceId() + "/demo/reset", null, b.token()).status()).isEqualTo(404);
        assertThat(get("/api/workspaces/" + b.workspaceId() + "/overview", a.token()).status()).isEqualTo(404);

        // An agent token is scoped to its own workspace: it cannot read another tenant's approval either.
        AgentCredentials creds = rotateAgentSecret(a);
        String tokenA = agentToken(creds, "Refund $250 for order 1042");
        Res ask = gateway(tokenA, "billing.issue_refund", refundArgs(250));
        assertThat(ask.status()).isEqualTo(202);

        Res crossApproval = post("/api/workspaces/" + b.workspaceId() + "/approvals/" + ask.text("approvalId") + "/approve",
                map("note", "cross tenant"), b.token());
        assertThat(crossApproval.status()).isEqualTo(404);

        // The workspace list only ever contains the caller's own workspaces.
        Res bWorkspaces = get("/api/workspaces", b.token());
        assertThat(bWorkspaces.status()).isEqualTo(200);
        assertThat(bWorkspaces.body()).hasSize(1);
        assertThat(bWorkspaces.body().get(0).path("id").asText()).isEqualTo(b.workspaceId());
    }

    @Test
    void workspaceRenameAndListingMembers() {
        Tenant tenant = signup();
        Res renamed = patch("/api/workspaces/" + tenant.workspaceId(), map("name", "RevOps Sandbox"), tenant.token());
        assertThat(renamed.status()).isEqualTo(200);
        assertThat(renamed.body().path("workspace").path("name").asText()).isEqualTo("RevOps Sandbox");

        Res details = get("/api/workspaces/" + tenant.workspaceId(), tenant.token());
        assertThat(details.status()).isEqualTo(200);
        assertThat(details.body().path("role").asText()).isIn("OWNER", "ADMIN");
        assertThat(details.body().path("members")).hasSize(1);
        assertThat(details.body().path("members").get(0).path("email").asText()).isEqualTo(tenant.email());

        Res members = get("/api/workspaces/" + tenant.workspaceId() + "/members", tenant.token());
        assertThat(members.status()).isEqualTo(200);
        assertThat(members.body()).hasSize(1);

        Res created = post("/api/workspaces", map("name", "Second Space"), tenant.token());
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().path("role").asText()).isIn("OWNER", "ADMIN");
        assertThat(get("/api/workspaces", tenant.token()).body()).hasSize(2);
    }

    @Test
    void nonAdminMembersCanReadButCannotMutate() {
        Tenant owner = signup();
        Tenant member = signup();

        // Add the second user to the first user's workspace as a plain MEMBER.
        jdbc.sql("INSERT INTO memberships (workspace_id, user_id, role, created_at) VALUES (:ws, :user, 'MEMBER', :at)")
                .param("ws", owner.workspaceId())
                .param("user", member.userId())
                .param("at", OffsetDateTime.now())
                .update();

        String ws = owner.workspaceId();
        // Reads are allowed for members.
        assertThat(get("/api/workspaces/" + ws + "/overview", member.token()).status()).isEqualTo(200);
        assertThat(get("/api/workspaces/" + ws + "/agents", member.token()).status()).isEqualTo(200);
        assertThat(get("/api/workspaces/" + ws + "/audit", member.token()).status()).isEqualTo(200);
        Res overview = get("/api/workspaces/" + ws + "/overview", member.token());
        assertThat(overview.body().path("role").asText()).isEqualTo("MEMBER");

        // Every privileged mutation is refused with 403 admin_required.
        Res agentIdRes = get("/api/workspaces/" + ws + "/agents", owner.token());
        String agentId = agentIdRes.body().get(0).path("id").asText();
        List<Res> forbidden = List.of(
                post("/api/workspaces/" + ws + "/agents", map("name", "Rogue"), member.token()),
                post("/api/workspaces/" + ws + "/agents/" + agentId + "/rotate-secret", null, member.token()),
                post("/api/workspaces/" + ws + "/agents/" + agentId + "/disable", null, member.token()),
                post("/api/workspaces/" + ws + "/agents/" + agentId + "/token", map("intent", "x"), member.token()),
                patch("/api/workspaces/" + ws, map("name", "Renamed by member"), member.token()),
                post("/api/workspaces/" + ws + "/credentials", map("name", "x", "kind", "API_KEY", "value", "secret"),
                        member.token()),
                put("/api/workspaces/" + ws + "/policy",
                        map("name", "x", "requireIntentCheck", false, "maxActionsPerDay", 1, "maxDailyAmount", 0,
                                "rules", List.of(map("name", "all", "effect", "ALLOW", "tools", List.of(),
                                        "conditions", List.of()))),
                        member.token()),
                put("/api/workspaces/" + ws + "/llm",
                        map("provider", "OPENAI", "model", "gpt-4o-mini", "apiKey", "sk-test"), member.token())
        );
        for (Res res : forbidden) {
            assertThat(res.status()).as("expected 403, got %s: %s", res.status(), res.raw()).isEqualTo(403);
            assertThat(res.text("error")).isEqualTo("admin_required");
        }
    }
}
