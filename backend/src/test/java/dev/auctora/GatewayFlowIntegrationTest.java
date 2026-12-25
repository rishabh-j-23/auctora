package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayFlowIntegrationTest extends ApiTestSupport {

    @Autowired
    JdbcClient jdbc;

    @Test
    void gatewayAppliesPolicyAndIntentGuardToAgentCalls() {
        Tenant tenant = signup();
        AgentCredentials creds = rotateAgentSecret(tenant);
        String token = agentToken(creds, "Refund $30 for order 1042 because the item arrived scratched.");

        // READ tool allowed, with a receipt committed to the audit chain.
        Res lookup = gateway(token, "billing.get_order", map("orderId", "1042"));
        assertThat(lookup.status()).isEqualTo(200);
        assertThat(lookup.text("decision")).isEqualTo("ALLOW");
        assertThat(lookup.body().path("result").path("found").asBoolean()).isTrue();
        assertThat(lookup.text("receiptId")).isNotBlank();

        // Deterministic deny for a $5000 refund; no approval is created.
        Res denied = gateway(token, "billing.issue_refund", refundArgs(5000));
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.text("decision")).isEqualTo("DENY");
        assertThat(denied.text("ruleId")).isEqualTo("rule-refund-deny");
        assertThat(denied.body().path("approvalId").isMissingNode()).isTrue();

        // Deterministic ASK for a $250 refund, with an expiry and an agent-pollable status.
        Res ask = gateway(token, "billing.issue_refund", refundArgs(250));
        assertThat(ask.status()).isEqualTo(202);
        assertThat(ask.text("decision")).isEqualTo("ASK");
        assertThat(ask.text("ruleId")).isEqualTo("rule-refund-ask");
        String approvalId = ask.text("approvalId");
        assertThat(approvalId).isNotBlank();
        assertThat(ask.text("approvalExpiresAt")).isNotBlank();

        Res polled = get("/gateway/v1/approvals/" + approvalId, token);
        assertThat(polled.status()).isEqualTo(200);
        assertThat(polled.text("status")).isEqualTo("PENDING");

        // Policy allows $40, but the human's intent only mentions $30, so the Intent Guard escalates.
        Res mismatch = gateway(token, "billing.issue_refund", refundArgs(40));
        assertThat(mismatch.status()).isEqualTo(202);
        assertThat(mismatch.text("decision")).isEqualTo("ASK");
        assertThat(mismatch.body().path("intent").path("verdict").asText()).isEqualTo("ESCALATE");
        assertThat(mismatch.body().path("intent").path("engine").asText()).isEqualTo("heuristic");
        assertThat(mismatch.text("approvalId")).isNotBlank();

        // The exact amount the human asked for is allowed without a human in the loop.
        Res aligned = gateway(token, "billing.issue_refund", refundArgs(30));
        assertThat(aligned.status()).isEqualTo(200);
        assertThat(aligned.text("decision")).isEqualTo("ALLOW");
        assertThat(aligned.body().path("intent").path("verdict").asText()).isEqualTo("ALIGNED");
        assertThat(aligned.body().path("result").path("refundId").asText()).isNotBlank();

        // An intent that names a different order is not covered by the stated intent.
        Res otherOrder = gateway(token, "billing.issue_refund",
                map("orderId", "1043", "amount", 30, "reason", "Wrong order"));
        assertThat(otherOrder.status()).isEqualTo(202);
        assertThat(otherOrder.body().path("intent").path("verdict").asText()).isEqualTo("ESCALATE");

        // Missing / malformed bearer tokens are rejected before any policy runs.
        Res noToken = post("/gateway/v1/actions",
                map("tool", "billing.get_order", "arguments", map("orderId", "1042")), null);
        assertThat(noToken.status()).isEqualTo(401);
        assertThat(noToken.text("error")).isEqualTo("missing_token");

        // An agent token is not a human session token.
        assertThat(get("/api/me", token).status()).isEqualTo(401);
        assertThat(get("/api/workspaces/" + tenant.workspaceId() + "/audit", token).status()).isEqualTo(401);
    }

    @Test
    void approvalExecutesExactlyOnceAndConflictingDecisionsAreRejected() {
        Tenant tenant = signup();
        Tenant member = signup();
        jdbc.sql("INSERT INTO memberships (workspace_id, user_id, role, created_at) VALUES (:ws, :user, 'MEMBER', :at)")
                .param("ws", tenant.workspaceId())
                .param("user", member.userId())
                .param("at", OffsetDateTime.now())
                .update();

        AgentCredentials creds = rotateAgentSecret(tenant);
        // Order 1042 has a $129 refundable balance, so a $120 refund can actually execute once approved.
        String token = agentToken(creds, "Refund $120 for order 1042 — the unit arrived cracked.");
        String ws = tenant.workspaceId();

        Res ask = gateway(token, "billing.issue_refund", refundArgs(120));
        assertThat(ask.status()).isEqualTo(202);
        String approvalId = ask.text("approvalId");

        // Members may view the queue but cannot approve.
        Res queue = get("/api/workspaces/" + ws + "/approvals?status=PENDING", member.token());
        assertThat(queue.status()).isEqualTo(200);
        assertThat(queue.body().findValuesAsText("id")).contains(approvalId);
        Res memberApprove = post("/api/workspaces/" + ws + "/approvals/" + approvalId + "/approve",
                map("note", "member trying"), member.token());
        assertThat(memberApprove.status()).isEqualTo(403);
        assertThat(memberApprove.text("error")).isEqualTo("admin_required");

        int executedBefore = countEvents(ws, tenant.token(), "action.executed");

        Res approved = post("/api/workspaces/" + ws + "/approvals/" + approvalId + "/approve",
                map("note", "Verified with the customer by phone"), tenant.token());
        assertThat(approved.status()).as(approved.raw()).isEqualTo(200);
        assertThat(approved.text("status")).isEqualTo("EXECUTED");
        assertThat(approved.body().path("result").path("success").asBoolean()).isTrue();
        String refundId = approved.body().path("result").path("result").path("refundId").asText();
        assertThat(refundId).isNotBlank();
        assertThat(approved.text("decisionNote")).isEqualTo("Verified with the customer by phone");
        assertThat(approved.body().path("decidedByName").asText()).isNotBlank();

        // Idempotent retry returns the stored result and does not execute the tool again.
        Res again = post("/api/workspaces/" + ws + "/approvals/" + approvalId + "/approve",
                map("note", "second click"), tenant.token());
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.text("status")).isEqualTo("EXECUTED");
        assertThat(again.body().path("result").path("result").path("refundId").asText()).isEqualTo(refundId);
        assertThat(countEvents(ws, tenant.token(), "action.executed")).isEqualTo(executedBefore + 1);

        // Conflicting decisions after execution are 409s.
        Res denyAfter = post("/api/workspaces/" + ws + "/approvals/" + approvalId + "/deny",
                map("note", "too late"), tenant.token());
        assertThat(denyAfter.status()).isEqualTo(409);

        // The agent can poll the approval it requested and sees the execution result.
        Res polled = get("/gateway/v1/approvals/" + approvalId, token);
        assertThat(polled.status()).isEqualTo(200);
        assertThat(polled.text("status")).isEqualTo("EXECUTED");

        // Approval records are listed newest first, and the executed one is no longer pending.
        Res executedList = get("/api/workspaces/" + ws + "/approvals?status=EXECUTED", tenant.token());
        assertThat(executedList.body().findValuesAsText("id")).contains(approvalId);
        Res pendingList = get("/api/workspaces/" + ws + "/approvals?status=PENDING", tenant.token());
        assertThat(pendingList.body().findValuesAsText("id")).doesNotContain(approvalId);

        // A second, separate approval is denied: nothing executes and no refund is created.
        Res secondAsk = gateway(token, "billing.issue_refund", refundArgs(110));
        assertThat(secondAsk.status()).isEqualTo(202);
        int executedNow = countEvents(ws, tenant.token(), "action.executed");
        Res denied = post("/api/workspaces/" + ws + "/approvals/" + secondAsk.text("approvalId") + "/deny",
                map("note", "Looks like a duplicate request"), tenant.token());
        assertThat(denied.status()).isEqualTo(200);
        assertThat(denied.text("status")).isEqualTo("DENIED");
        assertThat(denied.body().path("result").isMissingNode()).isTrue();
        assertThat(countEvents(ws, tenant.token(), "action.executed")).isEqualTo(executedNow);
        // Denying an already-denied approval is idempotent; approving it now conflicts.
        assertThat(post("/api/workspaces/" + ws + "/approvals/" + secondAsk.text("approvalId") + "/deny",
                null, tenant.token()).status()).isEqualTo(200);
        assertThat(post("/api/workspaces/" + ws + "/approvals/" + secondAsk.text("approvalId") + "/approve",
                null, tenant.token()).status()).isEqualTo(409);
    }

    @Test
    void auditLogIsHashChainedCompleteAndNeverLeaksSecrets() throws Exception {
        Tenant tenant = signup();
        AgentCredentials creds = rotateAgentSecret(tenant);
        String token = agentToken(creds, "Refund $120 for order 1042");
        String ws = tenant.workspaceId();

        Res ask = gateway(token, "billing.issue_refund", refundArgs(120));
        assertThat(post("/api/workspaces/" + ws + "/approvals/" + ask.text("approvalId") + "/approve",
                map("note", "approved"), tenant.token()).status()).isEqualTo(200);

        Res audit = get("/api/workspaces/" + ws + "/audit?limit=500", tenant.token());
        assertThat(audit.status()).isEqualTo(200);
        List<JsonNode> events = new ArrayList<>();
        audit.body().forEach(events::add);

        List<String> types = events.stream().map(e -> e.path("type").asText()).toList();
        // A policy-ASKed refund goes straight to approval, so no Intent Guard event is expected here;
        // the full approved lifecycle is: request -> policy -> approval -> broker -> execution.
        assertThat(types).contains("action.requested", "policy.decided", "approval.requested",
                "approval.decided", "credential.used", "action.executed",
                "agent.created", "policy.updated", "credential.created", "token.issued");

        // Newest first, contiguous descending sequence numbers, hash chain links every event.
        assertThat(events.get(0).path("type").asText()).isEqualTo("action.executed");
        for (int i = 0; i < events.size(); i++) {
            JsonNode e = events.get(i);
            assertThat(e.path("hash").asText()).hasSize(64);
            assertThat(e.path("prevHash").asText()).hasSize(64);
            if (i + 1 < events.size()) {
                assertThat(e.path("seq").asLong()).isEqualTo(events.get(i + 1).path("seq").asLong() + 1);
                assertThat(e.path("prevHash").asText()).isEqualTo(events.get(i + 1).path("hash").asText());
            }
        }

        // Secrets never reach the audit log: not the tool credential, agent secret or agent token.
        assertThat(audit.raw())
                .doesNotContain(creds.clientSecret())
                .doesNotContain(token)
                .doesNotContainPattern("demo_billing_[A-Za-z0-9_-]{8,}")
                .doesNotContainPattern("auc_sk_[A-Za-z0-9_-]{8,}");

        // Credential brokering is recorded with metadata, not the secret.
        JsonNode used = events.stream().filter(e -> e.path("type").asText().equals("credential.used")).findFirst().orElseThrow();
        assertThat(used.path("payload").path("tool").asText()).isEqualTo("billing.issue_refund");
        assertThat(used.path("payload").path("credentialId").asText()).isNotBlank();
        assertThat(used.path("payload").has("value")).isFalse();
        assertThat(used.path("payload").has("hint")).isFalse();
        assertThat(used.toString()).doesNotContain("demo_billing_");

        // The full chain verifies and the JSONL export is one line per event.
        Res verify = post("/api/workspaces/" + ws + "/audit/verify", null, tenant.token());
        assertThat(verify.status()).isEqualTo(200);
        assertThat(verify.body().path("valid").asBoolean()).isTrue();
        assertThat(verify.body().path("count").asLong()).isEqualTo(events.size());
        assertThat(verify.text("headHash")).isEqualTo(events.get(0).path("hash").asText());

        Res export = getAccept("/api/workspaces/" + ws + "/audit/export", "application/x-ndjson", tenant.token());
        assertThat(export.status()).as(export.raw()).isEqualTo(200);
        // JSONL export is in append order (oldest first), one line per chained event.
        String[] lines = export.raw().trim().split("\\R");
        assertThat(lines).hasSize(events.size());
        assertThat(lines[0]).contains("\"type\":\"credential.created\"");
        assertThat(lines[lines.length - 1]).contains("\"type\":\"action.executed\"");
        // The last exported hash equals the head of the list API (newest first).
        assertThat(json.readTree(lines[lines.length - 1]).path("hash").asText())
                .isEqualTo(events.get(0).path("hash").asText());

        // Single-event lookup is tenant scoped.
        String eventId = events.get(0).path("id").asText();
        assertThat(get("/api/workspaces/" + ws + "/audit/" + eventId, tenant.token()).status()).isEqualTo(200);
        Tenant other = signup();
        assertThat(get("/api/workspaces/" + ws + "/audit/" + eventId, other.token()).status()).isEqualTo(404);
    }

    @Test
    void disablingAnAgentCancelsApprovalsAndRevokesTokensPermanently() {
        Tenant tenant = signup();
        AgentCredentials creds = rotateAgentSecret(tenant);
        String token = agentToken(creds, "Refund $250 for order 1042");
        String ws = tenant.workspaceId();

        Res ask = gateway(token, "billing.issue_refund", refundArgs(250));
        assertThat(ask.status()).isEqualTo(202);
        String approvalId = ask.text("approvalId");

        Res disabled = post("/api/workspaces/" + ws + "/agents/" + creds.agentId() + "/disable", null, tenant.token());
        assertThat(disabled.status()).isEqualTo(200);
        assertThat(disabled.text("status")).isEqualTo("DISABLED");

        // Pending approvals are cancelled as part of disabling.
        Res cancelled = get("/api/workspaces/" + ws + "/approvals/" + approvalId, tenant.token());
        assertThat(cancelled.status()).isEqualTo(200);
        assertThat(cancelled.text("status")).isEqualTo("CANCELLED");
        // A cancelled approval cannot be approved.
        assertThat(post("/api/workspaces/" + ws + "/approvals/" + approvalId + "/approve", null, tenant.token())
                .status()).isEqualTo(409);

        // The token is dead immediately on both the REST gateway and the MCP endpoint.
        Res gw = gateway(token, "billing.get_order", map("orderId", "1042"));
        assertThat(gw.status()).isEqualTo(401);
        assertThat(gw.text("error")).isEqualTo("token_revoked");
        Res mcpCall = mcp(token, map("jsonrpc", "2.0", "id", 1, "method", "tools/list"));
        assertThat(mcpCall.status()).isEqualTo(401);
        assertThat(mcpCall.body().path("error").path("message").asText()).containsIgnoringCase("revoked");
        // The approval status endpoint also refuses the revoked token.
        assertThat(get("/gateway/v1/approvals/" + approvalId, token).status()).isEqualTo(401);

        // A disabled agent cannot be issued new tokens either.
        Res exchangeWhileDisabled = post("/api/v1/tokens",
                map("clientId", creds.clientId(), "clientSecret", creds.clientSecret(), "intent", "Check order"), null);
        assertThat(exchangeWhileDisabled.status()).isEqualTo(403);
        assertThat(exchangeWhileDisabled.text("error")).isEqualTo("agent_disabled");

        // Re-enabling does not resurrect old tokens; a fresh exchange is required.
        Res enabled = post("/api/workspaces/" + ws + "/agents/" + creds.agentId() + "/enable", null, tenant.token());
        assertThat(enabled.status()).isEqualTo(200);
        assertThat(enabled.text("status")).isEqualTo("ACTIVE");
        Res stale = gateway(token, "billing.get_order", map("orderId", "1042"));
        assertThat(stale.status()).isEqualTo(401);
        assertThat(stale.text("error")).isEqualTo("token_revoked");

        String fresh = agentToken(creds, "Check order 1042 status");
        Res allowed = gateway(fresh, "billing.get_order", map("orderId", "1042"));
        assertThat(allowed.status()).isEqualTo(200);
        assertThat(allowed.text("decision")).isEqualTo("ALLOW");
    }

    @Test
    void rotatingAnAgentSecretInvalidatesThePreviousSecret() {
        Tenant tenant = signup();
        AgentCredentials first = rotateAgentSecret(tenant);
        String ws = tenant.workspaceId();

        Res created = post("/api/workspaces/" + ws + "/agents",
                map("name", "Billing Reconciler", "description", "Nightly reconciliation"), tenant.token());
        assertThat(created.status()).isEqualTo(201);
        String newAgentId = created.body().path("agent").path("id").asText();
        String clientId = created.body().path("agent").path("clientId").asText();
        String secret = created.text("clientSecret");
        assertThat(secret).startsWith("auc_sk_");
        assertThat(clientId).startsWith("agt_");

        // List endpoint exposes only a prefix; the full secret is shown once.
        Res list = get("/api/workspaces/" + ws + "/agents", tenant.token());
        assertThat(list.body()).hasSize(2);
        assertThat(list.raw()).doesNotContain(secret);

        // Wrong secret and unknown client are rejected with 401.
        assertThat(post("/api/v1/tokens", map("clientId", clientId, "clientSecret", "wrong", "intent", "x"), null).status())
                .isEqualTo(401);
        assertThat(post("/api/v1/tokens", map("clientId", "auc_cid_nope", "clientSecret", secret, "intent", "x"), null).status())
                .isEqualTo(401);
        // A blank intent still yields a token, but it is bound to a placeholder intent that authorizes nothing specific.
        Res blankIntent = post("/api/v1/tokens", map("clientId", clientId, "clientSecret", secret, "intent", " "), null);
        assertThat(blankIntent.status()).isEqualTo(200);
        String blankToken = blankIntent.text("accessToken");
        assertThat(gateway(blankToken, "billing.get_order", map("orderId", "1042")).status()).isEqualTo(200);
        Res writeWithBlankIntent = gateway(blankToken, "billing.issue_refund", refundArgs(30));
        assertThat(writeWithBlankIntent.status()).isEqualTo(202);
        assertThat(writeWithBlankIntent.body().path("intent").path("verdict").asText()).isEqualTo("ESCALATE");

        String tokenBefore = agentToken(new AgentCredentials(newAgentId, clientId, secret), "Check order 1042");
        assertThat(gateway(tokenBefore, "billing.get_order", map("orderId", "1042")).status()).isEqualTo(200);
        // A refund that needs a human leaves a pending approval tied to this agent's token family.
        Res pending = gateway(tokenBefore, "billing.issue_refund", refundArgs(120));
        assertThat(pending.status()).isEqualTo(202);
        String pendingApprovalId = pending.text("approvalId");
        assertThat(get("/api/workspaces/" + ws + "/approvals/" + pendingApprovalId, tenant.token()).text("status"))
                .isEqualTo("PENDING");

        Res rotated = post("/api/workspaces/" + ws + "/agents/" + newAgentId + "/rotate-secret", null, tenant.token());
        assertThat(rotated.status()).isEqualTo(200);
        String newSecret = rotated.text("clientSecret");
        assertThat(newSecret).isNotEqualTo(secret).startsWith("auc_sk_");

        // Old secret no longer exchanges, tokens minted from it are revoked, and its pending approvals are cancelled.
        assertThat(post("/api/v1/tokens", map("clientId", clientId, "clientSecret", secret, "intent", "x"), null).status())
                .isEqualTo(401);
        assertThat(gateway(tokenBefore, "billing.get_order", map("orderId", "1042")).status()).isEqualTo(401);
        Res cancelled = get("/api/workspaces/" + ws + "/approvals/" + pendingApprovalId, tenant.token());
        assertThat(cancelled.text("status")).isEqualTo("CANCELLED");
        assertThat(cancelled.text("decisionNote")).contains("secret was rotated");
        // Even if a stale token had survived, a cancelled approval can no longer be approved into execution.
        assertThat(post("/api/workspaces/" + ws + "/approvals/" + pendingApprovalId + "/approve",
                map("note", "too late"), tenant.token()).status()).isEqualTo(409);
        // The new secret works.
        String tokenAfter = agentToken(new AgentCredentials(newAgentId, clientId, newSecret), "Check order 1042");
        assertThat(gateway(tokenAfter, "billing.get_order", map("orderId", "1042")).status()).isEqualTo(200);

        // Unused helper reference keeps the seeded agent healthy.
        assertThat(first.agentId()).isNotEqualTo(newAgentId);
    }

    private int countEvents(String ws, String token, String type) {
        Res audit = get("/api/workspaces/" + ws + "/audit?limit=500", token);
        assertThat(audit.status()).isEqualTo(200);
        int count = 0;
        for (JsonNode e : audit.body()) {
            if (type.equals(e.path("type").asText())) {
                count++;
            }
        }
        return count;
    }
}
