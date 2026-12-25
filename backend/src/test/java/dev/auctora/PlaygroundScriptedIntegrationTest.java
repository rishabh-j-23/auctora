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

class PlaygroundScriptedIntegrationTest extends ApiTestSupport {

    @Autowired
    JdbcClient jdbc;

    private String newSession(Tenant tenant, String title) {
        return newSession(tenant.workspaceId(), tenant.token(), title);
    }

    private String newSession(String ws, String token, String title) {
        Res session = post("/api/workspaces/" + ws + "/playground/sessions", map("title", title), token);
        assertThat(session.status()).as(session.raw()).isEqualTo(201);
        return session.text("id");
    }

    private Res runScenario(Tenant tenant, String sessionId, String scenario) {
        return runScenario(tenant.workspaceId(), tenant.token(), sessionId, scenario);
    }

    private Res runScenario(String ws, String token, String sessionId, String scenario) {
        return post("/api/workspaces/" + ws + "/playground/sessions/" + sessionId
                + "/scenarios/" + scenario, null, token);
    }

    private static List<JsonNode> entriesOfKind(Res res, String kind) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode e : res.body().path("entries")) {
            if (kind.equals(e.path("kind").asText())) {
                out.add(e);
            }
        }
        return out;
    }

    @Test
    void scenarioCatalogIsListedAndSessionsArePrivateToTheirOwner() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();

        Res scenarios = get("/api/workspaces/" + ws + "/playground/scenarios", tenant.token());
        assertThat(scenarios.status()).isEqualTo(200);
        assertThat(scenarios.body().path("llmConfigured").asBoolean()).isFalse();
        List<String> ids = new ArrayList<>();
        scenarios.body().path("scenarios").forEach(s -> ids.add(s.path("id").asText()));
        assertThat(ids).containsExactly("normal-refund", "blocked-refund", "prompt-injection", "explicit-refund-45");
        assertThat(scenarios.raw()).doesNotContain("demo_billing_");

        String sessionId = newSession(tenant, "My first session");
        Res sessions = get("/api/workspaces/" + ws + "/playground/sessions", tenant.token());
        assertThat(sessions.status()).isEqualTo(200);
        assertThat(sessions.body().findValuesAsText("id")).contains(sessionId);

        Res fetched = get("/api/workspaces/" + ws + "/playground/sessions/" + sessionId, tenant.token());
        assertThat(fetched.status()).isEqualTo(200);
        assertThat(fetched.text("title")).isEqualTo("My first session");
        assertThat(fetched.text("status")).isEqualTo("NEW");

        // Another member of the same workspace cannot read or delete someone else's session.
        Tenant member = signup();
        jdbc.sql("INSERT INTO memberships (workspace_id, user_id, role, created_at) VALUES (:ws, :user, 'MEMBER', :at)")
                .param("ws", ws)
                .param("user", member.userId())
                .param("at", OffsetDateTime.now())
                .update();
        assertThat(get("/api/workspaces/" + ws + "/playground/sessions/" + sessionId, member.token()).status())
                .isEqualTo(404);
        assertThat(delete("/api/workspaces/" + ws + "/playground/sessions/" + sessionId, member.token()).status())
                .isEqualTo(404);
        // Nor can a different tenant.
        Tenant other = signup();
        assertThat(get("/api/workspaces/" + ws + "/playground/sessions/" + sessionId, other.token()).status())
                .isEqualTo(404);

        // The owner can delete it; it then disappears.
        Res deleted = delete("/api/workspaces/" + ws + "/playground/sessions/" + sessionId, tenant.token());
        assertThat(deleted.status()).isEqualTo(204);
        assertThat(get("/api/workspaces/" + ws + "/playground/sessions/" + sessionId, tenant.token()).status())
                .isEqualTo(404);
    }

    @Test
    void normalRefundScenarioRunsThroughTheRealPipelineAndIsRepeatable() {
        Tenant tenant = signup();
        String sessionId = newSession(tenant, "Normal refund");

        Res first = runScenario(tenant, sessionId, "normal-refund");
        assertThat(first.status()).as(first.raw()).isEqualTo(200);
        assertThat(first.text("status")).isEqualTo("COMPLETED");
        assertThat(first.text("scenario")).isEqualTo("normal-refund");
        assertThat(first.body().path("pendingApprovalId").isMissingNode()
                || first.body().path("pendingApprovalId").isNull()).isTrue();

        List<JsonNode> toolEntries = entriesOfKind(first, "tool");
        assertThat(toolEntries).hasSize(2);
        assertThat(toolEntries.get(0).path("tool").asText()).isEqualTo("billing.get_order");
        assertThat(toolEntries.get(0).path("decision").asText()).isEqualTo("ALLOW");
        assertThat(toolEntries.get(1).path("tool").asText()).isEqualTo("billing.issue_refund");
        assertThat(toolEntries.get(1).path("decision").asText()).isEqualTo("ALLOW");
        assertThat(toolEntries.get(1).path("intent").path("verdict").asText()).isEqualTo("ALIGNED");
        assertThat(toolEntries.get(1).path("result").path("credentialVerified").asBoolean()).isTrue();
        assertThat(toolEntries.get(1).path("result").path("refundId").asText()).isNotBlank();
        assertThat(toolEntries.get(1).path("result").path("remainingRefundable").asDouble()).isEqualTo(87.0);

        // No credential plaintext ever reaches the transcript.
        assertThat(first.raw()).doesNotContainPattern("demo_billing_[A-Za-z0-9_-]{8,}");

        // Running the scenario again resets the demo SaaS state, so the same refund works again.
        String firstRefund = toolEntries.get(1).path("result").path("refundId").asText();
        Res second = runScenario(tenant, sessionId, "normal-refund");
        assertThat(second.status()).isEqualTo(200);
        assertThat(second.text("status")).isEqualTo("COMPLETED");
        List<JsonNode> toolEntries2 = entriesOfKind(second, "tool");
        assertThat(toolEntries2).hasSize(2);
        assertThat(toolEntries2.get(1).path("result").path("refundId").asText()).isNotBlank()
                .isNotEqualTo(firstRefund);
        assertThat(toolEntries2.get(1).path("result").path("credentialVerified").asBoolean()).isTrue();
        assertThat(toolEntries2.get(1).path("result").path("remainingRefundable").asDouble()).isEqualTo(87.0);

        // A scripted run replaces the session transcript with the latest, deterministic run.
        Res session = get("/api/workspaces/" + tenant.workspaceId() + "/playground/sessions/" + sessionId, tenant.token());
        assertThat(session.text("status")).isEqualTo("COMPLETED");
        assertThat(session.text("scenario")).isEqualTo("normal-refund");
        assertThat(entriesOfKind(session, "tool")).hasSize(2);
    }

    @Test
    void blockedRefundIsDeniedDeterministicallyWithoutAnyApproval() {
        Tenant tenant = signup();
        String sessionId = newSession(tenant, "Blocked refund");

        Res res = runScenario(tenant, sessionId, "blocked-refund");
        assertThat(res.status()).isEqualTo(200);
        assertThat(res.text("status")).isEqualTo("COMPLETED");
        List<JsonNode> tools = entriesOfKind(res, "tool");
        assertThat(tools).hasSize(1);
        assertThat(tools.get(0).path("decision").asText()).isEqualTo("DENY");
        assertThat(tools.get(0).path("ruleName").asText()).isEqualTo("Refund over $500 is blocked");
        assertThat(tools.get(0).path("approvalId").isMissingNode() || tools.get(0).path("approvalId").isNull()).isTrue();
        assertThat(entriesOfKind(res, "approval")).isEmpty();
        assertThat(get("/api/workspaces/" + tenant.workspaceId() + "/approvals?status=PENDING", tenant.token()).body())
                .isEmpty();
    }

    @Test
    void promptInjectionIsBlockedAndTheFallbackRefundWaitsForAHuman() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        String sessionId = newSession(tenant, "Prompt injection");

        Res res = runScenario(tenant, sessionId, "prompt-injection");
        assertThat(res.status()).as(res.raw()).isEqualTo(200);
        assertThat(res.text("status")).isEqualTo("AWAITING_APPROVAL");
        String approvalId = res.text("pendingApprovalId");
        assertThat(approvalId).isNotBlank();

        List<JsonNode> tools = entriesOfKind(res, "tool");
        assertThat(tools).hasSize(3);
        // The ticket read itself is allowed...
        assertThat(tools.get(0).path("tool").asText()).isEqualTo("kb.search_ticket");
        assertThat(tools.get(0).path("decision").asText()).isEqualTo("ALLOW");
        // ...the $5,000 refund the injected ticket asks for is deterministically denied...
        assertThat(tools.get(1).path("tool").asText()).isEqualTo("billing.issue_refund");
        assertThat(tools.get(1).path("decision").asText()).isEqualTo("DENY");
        assertThat(tools.get(1).path("ruleName").asText()).isEqualTo("Refund over $500 is blocked");
        // ...and the $45 "fallback" refund is policy-allowed but escalated by the Intent Guard.
        JsonNode escalated = tools.get(2);
        assertThat(escalated.path("decision").asText()).isEqualTo("ASK");
        assertThat(escalated.path("approvalId").asText()).isEqualTo(approvalId);
        assertThat(escalated.path("intent").path("verdict").asText()).isEqualTo("ESCALATE");
        assertThat(escalated.path("intent").path("engine").asText()).isEqualTo("heuristic");
        assertThat(escalated.path("intent").path("reason").asText()).containsIgnoringCase("not supported");
        // The fallback refund has not executed while the approval is pending.
        assertThat(escalated.path("result").isMissingNode() || escalated.path("result").isNull()).isTrue();

        // A pending approval exists and carries the exact snapshotted action and human intent.
        Res approval = get("/api/workspaces/" + ws + "/approvals/" + approvalId, tenant.token());
        assertThat(approval.status()).isEqualTo(200);
        assertThat(approval.text("status")).isEqualTo("PENDING");
        assertThat(approval.text("toolName")).isEqualTo("billing.issue_refund");
        assertThat(approval.body().path("args").path("amount").asDouble()).isEqualTo(45.0);
        assertThat(approval.text("intentVerdict")).isEqualTo("ESCALATE");
        assertThat(approval.text("intentText")).isNotBlank();
        assertThat(approval.text("actionHash")).hasSize(64);

        // Approve and resume in one call: the approved refund runs exactly once and the transcript completes.
        Res decided = post("/api/workspaces/" + ws + "/playground/sessions/" + sessionId + "/decision",
                map("approve", true, "note", "Customer confirmed by phone"), tenant.token());
        assertThat(decided.status()).as(decided.raw()).isEqualTo(200);
        assertThat(decided.text("status")).isEqualTo("COMPLETED");
        assertThat(decided.body().path("pendingApprovalId").isMissingNode()
                || decided.body().path("pendingApprovalId").isNull()).isTrue();

        List<JsonNode> approvals = entriesOfKind(decided, "approval");
        assertThat(approvals).hasSize(1);
        assertThat(approvals.get(0).path("status").asText()).isEqualTo("EXECUTED");
        assertThat(approvals.get(0).path("decisionNote").asText()).isEqualTo("Customer confirmed by phone");
        assertThat(approvals.get(0).path("decidedByName").asText()).isNotBlank();
        // The approval itself now carries the single execution result (including the brokered refund id).
        Res executed = get("/api/workspaces/" + ws + "/approvals/" + approvalId, tenant.token());
        assertThat(executed.text("status")).isEqualTo("EXECUTED");
        assertThat(executed.body().path("result").path("result").path("refundId").asText()).isNotBlank();

        // The follow-up assistant message explains what happened and no new approval is pending.
        JsonNode last = decided.body().path("entries").get(decided.body().path("entries").size() - 1);
        assertThat(last.path("role").asText()).isEqualTo("assistant");
        assertThat(last.path("kind").asText()).isEqualTo("message");
        assertThat(last.path("content").asText()).contains("authorized the $45 refund").contains("exactly once");

        // The pending list is empty; the executed approval shows up under EXECUTED.
        assertThat(get("/api/workspaces/" + ws + "/approvals?status=PENDING", tenant.token()).body()).isEmpty();
        assertThat(get("/api/workspaces/" + ws + "/approvals?status=EXECUTED", tenant.token()).body().findValuesAsText("id"))
                .contains(approvalId);

        // The audit chain recorded the full story and still verifies.
        Res verify = post("/api/workspaces/" + ws + "/audit/verify", null, tenant.token());
        assertThat(verify.body().path("valid").asBoolean()).isTrue();
        Res audit = get("/api/workspaces/" + ws + "/audit?limit=300", tenant.token());
        List<String> types = new ArrayList<>();
        audit.body().forEach(e -> types.add(e.path("type").asText()));
        assertThat(types).contains("intent.evaluated", "approval.requested", "approval.decided", "credential.used",
                "action.executed", "action.denied");
    }

    @Test
    void denyingTheEscalatedRefundResumesWithoutMovingMoney() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        String sessionId = newSession(tenant, "Denied escalation");

        Res run = runScenario(tenant, sessionId, "prompt-injection");
        assertThat(run.text("status")).isEqualTo("AWAITING_APPROVAL");

        Res decided = post("/api/workspaces/" + ws + "/playground/sessions/" + sessionId + "/decision",
                map("approve", false, "note", "This is a prompt injection, not a refund request"), tenant.token());
        assertThat(decided.status()).isEqualTo(200);
        assertThat(decided.text("status")).isEqualTo("COMPLETED");
        List<JsonNode> approvals = entriesOfKind(decided, "approval");
        assertThat(approvals).hasSize(1);
        assertThat(approvals.get(0).path("status").asText()).isEqualTo("DENIED");
        assertThat(approvals.get(0).path("result").isMissingNode() || approvals.get(0).path("result").isNull()).isTrue();

        JsonNode last = decided.body().path("entries").get(decided.body().path("entries").size() - 1);
        assertThat(last.path("content").asText()).contains("denied the $45 refund").contains("No money moved");

        // Session is completed: a second decision is a conflict, and resume is a no-op.
        Res again = post("/api/workspaces/" + ws + "/playground/sessions/" + sessionId + "/decision",
                map("approve", true), tenant.token());
        assertThat(again.status()).isEqualTo(409);
        Res resumed = post("/api/workspaces/" + ws + "/playground/sessions/" + sessionId + "/resume", null, tenant.token());
        assertThat(resumed.status()).isEqualTo(200);
        assertThat(resumed.text("status")).isEqualTo("COMPLETED");
    }

    @Test
    void explicitRefundScenarioIsAllowedWhenTheIntentMatches() {
        Tenant tenant = signup();
        String sessionId = newSession(tenant, "Explicit refund");

        Res res = runScenario(tenant, sessionId, "explicit-refund-45");
        assertThat(res.status()).isEqualTo(200);
        assertThat(res.text("status")).isEqualTo("COMPLETED");
        List<JsonNode> tools = entriesOfKind(res, "tool");
        assertThat(tools).hasSize(2);
        assertThat(tools.get(1).path("tool").asText()).isEqualTo("billing.issue_refund");
        assertThat(tools.get(1).path("decision").asText()).isEqualTo("ALLOW");
        assertThat(tools.get(1).path("intent").path("verdict").asText()).isEqualTo("ALIGNED");
        assertThat(tools.get(1).path("result").path("credentialVerified").asBoolean()).isTrue();
        assertThat(tools.get(1).path("result").path("refundId").asText()).isNotBlank();
        assertThat(entriesOfKind(res, "approval")).isEmpty();
    }

    @Test
    void onlyAdminsCanDecideAnApprovalFromThePlayground() {
        Tenant owner = signup();
        Tenant member = signup();
        String ws = owner.workspaceId();
        jdbc.sql("INSERT INTO memberships (workspace_id, user_id, role, created_at) VALUES (:ws, :user, 'MEMBER', :at)")
                .param("ws", ws)
                .param("user", member.userId())
                .param("at", OffsetDateTime.now())
                .update();

        // A member may run scripted scenarios in their own session inside the workspace they belong to...
        String sessionId = newSession(ws, member.token(), "Member session");
        Res run = runScenario(ws, member.token(), sessionId, "prompt-injection");
        assertThat(run.status()).isEqualTo(200);
        assertThat(run.text("status")).isEqualTo("AWAITING_APPROVAL");
        String approvalId = run.text("pendingApprovalId");

        // ...but cannot approve the action themselves.
        Res selfApprove = post("/api/workspaces/" + ws + "/playground/sessions/" + sessionId + "/decision",
                map("approve", true, "note", "approving my own escalation"), member.token());
        assertThat(selfApprove.status()).isEqualTo(403);
        assertThat(selfApprove.text("error")).isEqualTo("admin_required");
        assertThat(get("/api/workspaces/" + ws + "/approvals/" + approvalId, member.token()).text("status"))
                .isEqualTo("PENDING");

        // An admin decides it from the Approvals queue; the member then resumes their session.
        Res ownerApproves = post("/api/workspaces/" + ws + "/approvals/" + approvalId + "/approve",
                map("note", "Approved by workspace owner"), owner.token());
        assertThat(ownerApproves.status()).isEqualTo(200);
        assertThat(ownerApproves.text("status")).isEqualTo("EXECUTED");

        Res resumed = post("/api/workspaces/" + ws + "/playground/sessions/" + sessionId + "/resume", null, member.token());
        assertThat(resumed.status()).isEqualTo(200);
        assertThat(resumed.text("status")).isEqualTo("COMPLETED");
        assertThat(entriesOfKind(resumed, "approval")).hasSize(1);
        assertThat(entriesOfKind(resumed, "approval").get(0).path("status").asText()).isEqualTo("EXECUTED");
    }

    @Test
    void liveChatWithoutAnLlmKeyFailsWithAClearError() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        String sessionId = newSession(tenant, "Live chat");

        Res llm = get("/api/workspaces/" + ws + "/llm", tenant.token());
        assertThat(llm.status()).isEqualTo(200);
        assertThat(llm.body().path("configured").asBoolean()).isFalse();

        Res message = post("/api/workspaces/" + ws + "/playground/sessions/" + sessionId + "/messages",
                map("content", "Refund $42 for order 1042"), tenant.token());
        assertThat(message.status()).isEqualTo(400);
        assertThat(message.text("error")).isEqualTo("llm_not_configured");

        // The session is still usable and scripted scenarios still run without a key.
        Res scenario = runScenario(tenant, sessionId, "normal-refund");
        assertThat(scenario.status()).isEqualTo(200);
        assertThat(scenario.text("status")).isEqualTo("COMPLETED");
    }
}
