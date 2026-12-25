package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PolicyEngineIntegrationTest extends ApiTestSupport {

    private static List<Map<String, Object>> draftRules(int smallLimit) {
        return List.of(
                map("id", "rule-read", "name", "Read-only lookups", "effect", "ALLOW",
                        "tools", tools("billing.get_order", "crm.get_customer", "kb.search_ticket"),
                        "conditions", List.of()),
                map("id", "rule-refund-small", "name", "Refund up to $" + smallLimit, "effect", "ALLOW",
                        "tools", tools("billing.issue_refund"), "conditions", List.of("args.amount <= " + smallLimit)),
                map("id", "rule-refund-ask", "name", "Refund $" + smallLimit + "-$500 needs a human", "effect", "ASK",
                        "tools", tools("billing.issue_refund"),
                        "conditions", List.of("args.amount > " + smallLimit + " && args.amount <= 500")),
                map("id", "rule-refund-deny", "name", "Refund over $500 is blocked", "effect", "DENY",
                        "tools", tools("billing.issue_refund"), "conditions", List.of("args.amount > 500"))
        );
    }

    private static Map<String, Object> policyBody(String name, boolean intentCheck, int maxActions,
                                                  double maxAmount, List<Map<String, Object>> rules) {
        return map("name", name, "requireIntentCheck", intentCheck, "maxActionsPerDay", maxActions,
                "maxDailyAmount", maxAmount, "rules", rules);
    }

    @Test
    void defaultPolicyIsVersionedAndSeeded() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();

        Res policy = get("/api/workspaces/" + ws + "/policy", tenant.token());
        assertThat(policy.status()).isEqualTo(200);
        assertThat(policy.text("name")).isEqualTo("Support Safety Policy");
        assertThat(policy.body().path("version").asInt()).isEqualTo(1);
        assertThat(policy.body().path("active").asBoolean()).isTrue();
        assertThat(policy.body().path("requireIntentCheck").asBoolean()).isTrue();
        assertThat(policy.body().path("maxActionsPerDay").asInt()).isEqualTo(500);
        assertThat(policy.body().path("maxDailyAmount").asDouble()).isEqualTo(500.0);
        assertThat(policy.body().path("rules")).hasSize(4);

        Res history = get("/api/workspaces/" + ws + "/policies", tenant.token());
        assertThat(history.status()).isEqualTo(200);
        assertThat(history.body()).hasSize(1);
    }

    @Test
    void invalidPoliciesAreRejectedWithoutPublishing() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();

        Res unknownTool = put("/api/workspaces/" + ws + "/policy",
                policyBody("Bad", true, 100, 100, List.of(
                        map("name", "broken", "effect", "ALLOW", "tools", tools("no.such_tool"), "conditions", List.of()))),
                tenant.token());
        assertThat(unknownTool.status()).isEqualTo(400);
        assertThat(unknownTool.text("error")).isEqualTo("invalid_policy");

        Res emptyRules = put("/api/workspaces/" + ws + "/policy",
                policyBody("Bad", true, 100, 100, List.of()), tenant.token());
        assertThat(emptyRules.status()).isEqualTo(400);

        Res badEffect = put("/api/workspaces/" + ws + "/policy",
                policyBody("Bad", true, 100, 100, List.of(
                        map("name", "odd", "effect", "MAYBE", "tools", List.of(), "conditions", List.of()))),
                tenant.token());
        assertThat(badEffect.status()).isEqualTo(400);

        Res badExpression = put("/api/workspaces/" + ws + "/policy",
                policyBody("Bad", true, 100, 100, List.of(
                        map("name", "odd", "effect", "ALLOW", "tools", List.of(), "conditions", List.of("args.amount <=")))),
                tenant.token());
        assertThat(badExpression.status()).isEqualTo(400);

        Res badName = put("/api/workspaces/" + ws + "/policy",
                policyBody("  ", true, 100, 100, draftRules(80)), tenant.token());
        assertThat(badName.status()).isEqualTo(400);

        Res zeroActions = put("/api/workspaces/" + ws + "/policy",
                policyBody("Bad", true, 0, 100, draftRules(80)), tenant.token());
        assertThat(zeroActions.status()).isEqualTo(400);

        Res negativeAmount = put("/api/workspaces/" + ws + "/policy",
                policyBody("Bad", true, 10, -1, draftRules(80)), tenant.token());
        assertThat(negativeAmount.status()).isEqualTo(400);

        // None of the rejected attempts created a version.
        Res policy = get("/api/workspaces/" + ws + "/policy", tenant.token());
        assertThat(policy.body().path("version").asInt()).isEqualTo(1);
        assertThat(get("/api/workspaces/" + ws + "/policies", tenant.token()).body()).hasSize(1);
    }

    @Test
    void dryRunEvaluatesUnsavedDraftsAndPublishingTakesEffectImmediately() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        AgentCredentials creds = rotateAgentSecret(tenant);
        String token = agentToken(creds, "Refund $90 for order 1042 because the box was crushed.");
        List<Map<String, Object>> rules = draftRules(80);

        // Dry-run does not save anything.
        Res dryAsk = post("/api/workspaces/" + ws + "/policy/test",
                map("tool", "billing.issue_refund", "args", map("orderId", "1042", "amount", 90),
                        "name", "Draft", "requireIntentCheck", true, "maxActionsPerDay", 500, "maxDailyAmount", 500,
                        "rules", rules), tenant.token());
        assertThat(dryAsk.status()).isEqualTo(200);
        assertThat(dryAsk.text("effect")).isEqualTo("ASK");
        assertThat(dryAsk.text("ruleId")).isEqualTo("rule-refund-ask");
        assertThat(dryAsk.text("ruleName")).isEqualTo("Refund $80-$500 needs a human");
        assertThat(dryAsk.body().path("intentCheckApplies").asBoolean()).isFalse();

        Res dryAllow = post("/api/workspaces/" + ws + "/policy/test",
                map("tool", "billing.issue_refund", "args", map("amount", 60),
                        "name", "Draft", "requireIntentCheck", true, "rules", rules), tenant.token());
        assertThat(dryAllow.text("effect")).isEqualTo("ALLOW");
        assertThat(dryAllow.body().path("intentCheckApplies").asBoolean()).isTrue();

        // Read-only tools never reach the Intent Guard, so the flag is false for them even under ALLOW.
        Res dryRead = post("/api/workspaces/" + ws + "/policy/test",
                map("tool", "billing.get_order", "args", map("orderId", "1042"),
                        "name", "Draft", "requireIntentCheck", true, "rules", rules), tenant.token());
        assertThat(dryRead.text("effect")).isEqualTo("ALLOW");
        assertThat(dryRead.body().path("intentCheckApplies").asBoolean()).isFalse();

        Res dryDeny = post("/api/workspaces/" + ws + "/policy/test",
                map("tool", "billing.issue_refund", "args", map("amount", 501),
                        "name", "Draft", "requireIntentCheck", true, "rules", rules), tenant.token());
        assertThat(dryDeny.text("effect")).isEqualTo("DENY");
        assertThat(dryDeny.text("ruleName")).isEqualTo("Refund over $500 is blocked");

        // Default deny for a tool no rule mentions.
        Res dryDefault = post("/api/workspaces/" + ws + "/policy/test",
                map("tool", "billing.issue_refund", "args", map("amount", 10),
                        "name", "Draft", "requireIntentCheck", true, "rules", List.of(
                                map("name", "only lookups", "effect", "ALLOW", "tools", tools("billing.get_order"),
                                        "conditions", List.of()))), tenant.token());
        assertThat(dryDefault.text("effect")).isEqualTo("DENY");
        assertThat(dryDefault.body().path("ruleId").isMissingNode() || dryDefault.body().path("ruleId").isNull()).isTrue();

        // Still version 1: dry runs never publish.
        assertThat(get("/api/workspaces/" + ws + "/policy", tenant.token()).body().path("version").asInt()).isEqualTo(1);

        // A condition that references a missing argument simply does not match; no 500s.
        Res dryMissingArg = post("/api/workspaces/" + ws + "/policy/test",
                map("tool", "billing.issue_refund", "args", map(), "name", "Draft", "requireIntentCheck", true,
                        "rules", rules), tenant.token());
        assertThat(dryMissingArg.status()).isEqualTo(200);
        assertThat(dryMissingArg.text("effect")).isEqualTo("DENY");

        // Publish version 2.
        Res saved = put("/api/workspaces/" + ws + "/policy",
                policyBody("Support Safety Policy", true, 500, 500, rules), tenant.token());
        assertThat(saved.status()).as(saved.raw()).isEqualTo(200);
        assertThat(saved.body().path("version").asInt()).isEqualTo(2);
        assertThat(saved.body().path("active").asBoolean()).isTrue();

        // The next gateway call uses version 2 immediately: $90 now goes to a human.
        Res underNew = gateway(token, "billing.issue_refund", refundArgs(90));
        assertThat(underNew.status()).isEqualTo(202);
        assertThat(underNew.text("ruleId")).isEqualTo("rule-refund-ask");
        assertThat(underNew.text("decision")).isEqualTo("ASK");

        // $60 is allowed and matches the stated $90 intent? No — the Intent Guard sees the amount differs.
        // The intent names $90, the call asks for $60, so it is escalated as an intent mismatch.
        Res mismatchBelowLimit = gateway(token, "billing.issue_refund", refundArgs(60));
        assertThat(mismatchBelowLimit.status()).isEqualTo(202);
        assertThat(mismatchBelowLimit.body().path("intent").path("verdict").asText()).isEqualTo("ESCALATE");

        // History is newest first; the old version remains, inactive.
        Res history = get("/api/workspaces/" + ws + "/policies", tenant.token());
        assertThat(history.body()).hasSize(2);
        assertThat(history.body().get(0).path("version").asInt()).isEqualTo(2);
        assertThat(history.body().get(0).path("active").asBoolean()).isTrue();
        assertThat(history.body().get(1).path("version").asInt()).isEqualTo(1);
        assertThat(history.body().get(1).path("active").asBoolean()).isFalse();
        assertThat(history.body().get(1).path("rules")).hasSize(4);
        // Both rule sets are preserved verbatim: v2 lowered the auto-allow threshold from $100 to $80.
        assertThat(history.raw()).contains("Refund up to $80").contains("Refund up to $100");

        // Publishing another version replaces the active pointer and bumps the version.
        Res v3 = put("/api/workspaces/" + ws + "/policy",
                policyBody("Support Safety Policy", true, 500, 500, draftRules(100)), tenant.token());
        assertThat(v3.body().path("version").asInt()).isEqualTo(3);
        assertThat(get("/api/workspaces/" + ws + "/policies", tenant.token()).body()).hasSize(3);
    }

    @Test
    void defaultDenyAppliesWhenNoRuleMatches() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        AgentCredentials creds = rotateAgentSecret(tenant);
        String token = agentToken(creds, "Check order 1042");

        Res saved = put("/api/workspaces/" + ws + "/policy",
                policyBody("Lookups only", true, 100, 100, List.of(
                        map("id", "rule-read", "name", "Lookups only", "effect", "ALLOW",
                                "tools", tools("billing.get_order"), "conditions", List.of()))), tenant.token());
        assertThat(saved.status()).isEqualTo(200);

        assertThat(gateway(token, "billing.get_order", map("orderId", "1042")).status()).isEqualTo(200);
        Res denied = gateway(token, "crm.get_customer", map("customerId", "CUS-1001"));
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.text("decision")).isEqualTo("DENY");
        assertThat(denied.text("reason")).contains("default deny");
    }

    @Test
    void denyBeatsAskWhichBeatsAllowRegardlessOfRuleOrder() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        AgentCredentials creds = rotateAgentSecret(tenant);
        String token = agentToken(creds, "Refund $60 for order 1042 because it arrived damaged.");

        // Rules are deliberately ordered ALLOW, ASK, DENY; DENY must still win for amounts > 200.
        Res saved = put("/api/workspaces/" + ws + "/policy",
                policyBody("Precedence test", false, 100, 1000, List.of(
                        map("id", "r-allow", "name", "Allow refunds up to $100", "effect", "ALLOW",
                                "tools", tools("billing.issue_refund"), "conditions", List.of("args.amount <= 100")),
                        map("id", "r-ask", "name", "Ask for mid-size refunds", "effect", "ASK",
                                "tools", tools("billing.issue_refund"), "conditions", List.of("args.amount > 100")),
                        map("id", "r-deny", "name", "Deny large refunds", "effect", "DENY",
                                "tools", tools("billing.issue_refund"), "conditions", List.of("args.amount > 200")))
                ), tenant.token());
        assertThat(saved.status()).isEqualTo(200);

        // Refund $30 is within both the $100 auto-allow threshold and order 1042's refundable balance.
        assertThat(gateway(token, "billing.issue_refund", refundArgs(30)).status()).isEqualTo(200);
        // $150 is above $100 so it needs a human; $250 also trips the DENY rule which must win over ASK.
        Res mid = gateway(token, "billing.issue_refund", refundArgs(150));
        assertThat(mid.status()).isEqualTo(202);
        assertThat(mid.text("ruleId")).isEqualTo("r-ask");
        Res large = gateway(token, "billing.issue_refund", refundArgs(250));
        assertThat(large.status()).isEqualTo(403);
        assertThat(large.text("ruleId")).isEqualTo("r-deny");

        // Disabling the Intent Guard requirement lets a policy-allowed write through even when the intent differs.
        Res noIntentCheck = put("/api/workspaces/" + ws + "/policy",
                policyBody("Precedence test", false, 100, 1000, List.of(
                        map("id", "r-allow", "name", "Allow refunds up to $100", "effect", "ALLOW",
                                "tools", tools("billing.issue_refund"), "conditions", List.of("args.amount <= 100")))
                ), tenant.token());
        assertThat(noIntentCheck.status()).isEqualTo(200);
        // The token's intent names $60, the call asks for $30 — with the intent check off this is still ALLOW.
        Res allowed = gateway(token, "billing.issue_refund", refundArgs(30));
        assertThat(allowed.status()).isEqualTo(200);
        assertThat(allowed.text("decision")).isEqualTo("ALLOW");
        assertThat(allowed.body().path("intent").isMissingNode() || allowed.body().path("intent").isNull()).isTrue();
    }

    @Test
    void dailyActionLimitBlocksFurtherCalls() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        AgentCredentials creds = rotateAgentSecret(tenant);
        String token = agentToken(creds, "Check order 1042");

        Res saved = put("/api/workspaces/" + ws + "/policy",
                policyBody("Tight limit", true, 1, 1000, List.of(
                        map("id", "r-read", "name", "Reads", "effect", "ALLOW",
                                "tools", tools("billing.get_order"), "conditions", List.of()))), tenant.token());
        assertThat(saved.status()).isEqualTo(200);

        Res first = gateway(token, "billing.get_order", map("orderId", "1042"));
        assertThat(first.status()).isEqualTo(200);
        assertThat(first.text("decision")).isEqualTo("ALLOW");

        Res second = gateway(token, "billing.get_order", map("orderId", "1043"));
        assertThat(second.status()).isEqualTo(403);
        assertThat(second.text("decision")).isEqualTo("DENY");
        assertThat(second.text("reason")).contains("Daily action limit reached");
        assertThat(second.body().path("ruleId").isMissingNode() || second.body().path("ruleId").isNull()).isTrue();

        // Denied calls do not count towards usage and no approval is created for a limit denial.
        Res overview = get("/api/workspaces/" + ws + "/overview", tenant.token());
        assertThat(overview.body().path("usage").path("actionsToday").asInt()).isEqualTo(1);
        assertThat(overview.body().path("pendingApprovals").asInt()).isZero();
    }

    @Test
    void auditRecordsPolicyDecisionsForUpdatedPolicy() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        AgentCredentials creds = rotateAgentSecret(tenant);
        String token = agentToken(creds, "Check order 1042");

        put("/api/workspaces/" + ws + "/policy",
                policyBody("Reads only", true, 50, 100, List.of(
                        map("id", "r-read", "name", "Reads", "effect", "ALLOW",
                                "tools", tools("billing.get_order"), "conditions", List.of()))), tenant.token());
        gateway(token, "billing.get_order", map("orderId", "1042"));
        gateway(token, "crm.get_customer", map("customerId", "CUS-1001"));

        Res audit = get("/api/workspaces/" + ws + "/audit?limit=200", tenant.token());
        List<String> types = new ArrayList<>();
        audit.body().forEach(e -> types.add(e.path("type").asText()));
        assertThat(types).contains("policy.updated", "policy.decided", "action.requested", "action.executed", "action.denied");

        // The workspace was seeded with v1 (also logged as policy.updated); the newest entry is our v2 publish.
        List<JsonNode> updates = new ArrayList<>();
        audit.body().forEach(e -> {
            if ("policy.updated".equals(e.path("type").asText())) {
                updates.add(e);
            }
        });
        assertThat(updates).hasSize(2);
        assertThat(updates.get(0).path("payload").path("version").asInt()).isEqualTo(2);
        assertThat(updates.get(1).path("payload").path("version").asInt()).isEqualTo(1);

        assertThat(post("/api/workspaces/" + ws + "/audit/verify", null, tenant.token())
                .body().path("valid").asBoolean()).isTrue();
    }
}
