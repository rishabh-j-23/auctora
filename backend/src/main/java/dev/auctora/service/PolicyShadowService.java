package dev.auctora.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Shadow mode (M3.3): evaluates a drafted policy alongside the active one on every gateway call and
 * records differences in the audit chain. It never changes the enforcement decision.
 */
@Service
public class PolicyShadowService {
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final PolicyService policies;
    private final AuditService audit;

    public PolicyShadowService(JdbcClient jdbc, ObjectMapper mapper, PolicyService policies, AuditService audit) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.policies = policies;
        this.audit = audit;
    }

    @Transactional
    public ShadowConfig configure(String workspaceId, String userId, PolicyService.PolicyRow draft) {
        if (draft == null) {
            throw ApiException.badRequest("invalid_policy", "A shadow policy draft is required.");
        }
        List<PolicyService.PolicyRule> valid = policies.validateDraftRules(workspaceId, draft.rules());
        String json = toJson(valid);
        OffsetDateTime now = Ids.now();
        String name = draft.name() == null || draft.name().isBlank() ? "Shadow draft" : draft.name().trim();
        if (name.length() > 160) name = name.substring(0, 160);

        // DELETE + INSERT inside the transaction stays compatible with both PostgreSQL and test H2.
        jdbc.sql("DELETE FROM policy_shadow WHERE workspace_id = :ws").param("ws", workspaceId).update();
        jdbc.sql("""
                        INSERT INTO policy_shadow (workspace_id, name, require_intent_check, max_actions_per_day,
                                                   max_daily_amount, rules, created_by, created_at)
                        VALUES (:ws, :name, :intent, :maxActions, :maxAmount, :rules, :by, :at)
                        """)
                .param("ws", workspaceId)
                .param("name", name)
                .param("intent", draft.requireIntentCheck())
                .param("maxActions", draft.maxActionsPerDay())
                .param("maxAmount", draft.maxDailyAmount())
                .param("rules", json)
                .param("by", userId)
                .param("at", now)
                .update();

        audit.log(workspaceId, "policy.shadow_configured",
                Map.of("name", name, "ruleCount", valid.size(), "requireIntentCheck", draft.requireIntentCheck()));
        return new ShadowConfig(name, draft.requireIntentCheck(), draft.maxActionsPerDay(),
                draft.maxDailyAmount(), valid, userId, now);
    }

    @Transactional
    public void clear(String workspaceId) {
        int removed = jdbc.sql("DELETE FROM policy_shadow WHERE workspace_id = :ws")
                .param("ws", workspaceId).update();
        if (removed > 0) {
            audit.log(workspaceId, "policy.shadow_cleared", Map.of());
        }
    }

    public Optional<ShadowConfig> get(String workspaceId) {
        return jdbc.sql("""
                        SELECT name, require_intent_check, max_actions_per_day, max_daily_amount,
                               rules, created_by, created_at
                        FROM policy_shadow WHERE workspace_id = :ws
                        """)
                .param("ws", workspaceId)
                .query((rs, rowNum) -> new ShadowConfig(
                        rs.getString("name"),
                        rs.getBoolean("require_intent_check"),
                        rs.getInt("max_actions_per_day"),
                        rs.getDouble("max_daily_amount"),
                        parseRules(rs.getString("rules")),
                        rs.getString("created_by"),
                        rs.getObject("created_at", OffsetDateTime.class)))
                .optional();
    }

    /** Purely observational: evaluates shadow rules and records a comparison event. */
    public ShadowDecision evaluate(String workspaceId, String toolName, Map<String, Object> args,
                                   PolicyService.Actor actor, String activeEffect) {
        Optional<ShadowConfig> config = get(workspaceId);
        if (config.isEmpty()) {
            return null;
        }
        ShadowConfig shadow = config.get();
        PolicyService.PolicyRow preview = new PolicyService.PolicyRow("shadow", workspaceId, shadow.name(),
                0, false, shadow.requireIntentCheck(), shadow.maxActionsPerDay(), shadow.maxDailyAmount(),
                shadow.rules(), shadow.createdAt(), shadow.createdBy());
        PolicyService.Decision decision = policies.evaluate(preview, toolName, args, actor);
        boolean agreement = activeEffect.equals(decision.effect());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("shadowName", shadow.name());
        payload.put("tool", toolName);
        payload.put("activeEffect", activeEffect);
        payload.put("shadowEffect", decision.effect());
        payload.put("ruleId", decision.ruleId());
        payload.put("agreement", agreement);
        audit.log(workspaceId, "policy.shadow_decided", payload);
        return new ShadowDecision(shadow.name(), activeEffect, decision.effect(), decision.ruleId(), agreement);
    }

    private String toJson(List<PolicyService.PolicyRule> rules) {
        try {
            return mapper.writeValueAsString(rules);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<PolicyService.PolicyRule> parseRules(String json) {
        try {
            return mapper.readValue(json, new TypeReference<>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt shadow policy rules", e);
        }
    }

    public record ShadowConfig(String name, boolean requireIntentCheck, int maxActionsPerDay,
                               double maxDailyAmount, List<PolicyService.PolicyRule> rules,
                               String createdBy, OffsetDateTime createdAt) {
    }

    public record ShadowDecision(String shadowName, String activeEffect, String shadowEffect,
                                 String ruleId, boolean agreement) {
    }
}
