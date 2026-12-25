package dev.auctora.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.context.expression.MapAccessor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Service
public class PolicyService {
    private static final Set<String> EFFECTS = Set.of("ALLOW", "ASK", "DENY");
    private static final int MAX_RULES = 60;

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final AuditService audit;
    private final ExpressionParser parser = new SpelExpressionParser();

    public PolicyService(JdbcClient jdbc, ObjectMapper mapper, AuditService audit) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.audit = audit;
    }

    public Optional<PolicyRow> activeForAgent(String workspaceId, String agentId) {
        Optional<PolicyRow> bound = jdbc.sql("""
                        SELECT p.id, p.workspace_id, p.name, p.version, p.active, p.require_intent_check,
                               p.max_actions_per_day, p.max_daily_amount, p.rules, p.created_at, p.created_by
                        FROM policies p
                        JOIN agent_policies ap ON ap.policy_id = p.id
                        WHERE p.workspace_id = :ws AND p.active = TRUE AND ap.agent_id = :agent
                        """)
                .param("ws", workspaceId)
                .param("agent", agentId)
                .query((rs, rowNum) -> mapRow(rs))
                .optional();
        if (bound.isPresent()) {
            return bound;
        }
        return active(workspaceId);
    }

    public Optional<PolicyRow> active(String workspaceId) {
        return jdbc.sql("""
                        SELECT id, workspace_id, name, version, active, require_intent_check,
                               max_actions_per_day, max_daily_amount, rules, created_at, created_by
                        FROM policies WHERE workspace_id = :ws AND active = TRUE
                        ORDER BY version DESC LIMIT 1
                        """)
                .param("ws", workspaceId)
                .query((rs, rowNum) -> mapRow(rs))
                .optional();
    }

    public List<PolicyRow> history(String workspaceId) {
        return jdbc.sql("""
                        SELECT id, workspace_id, name, version, active, require_intent_check,
                               max_actions_per_day, max_daily_amount, rules, created_at, created_by
                        FROM policies WHERE workspace_id = :ws
                        ORDER BY version DESC LIMIT 50
                        """)
                .param("ws", workspaceId)
                .query((rs, rowNum) -> mapRow(rs))
                .list();
    }

    public PolicyRow requireActive(String workspaceId) {
        return active(workspaceId)
                .orElseThrow(() -> ApiException.notFound("policy_not_found", "No active policy in this workspace."));
    }

    @Transactional
    public PolicyRow update(String workspaceId, String userId, String name, boolean requireIntentCheck,
                            int maxActionsPerDay, double maxDailyAmount, List<PolicyRule> rules) {
        if (name == null || name.isBlank()) {
            throw ApiException.badRequest("invalid_policy", "Policy name is required.");
        }
        if (maxActionsPerDay < 1 || maxActionsPerDay > 1_000_000) {
            throw ApiException.badRequest("invalid_policy", "maxActionsPerDay must be between 1 and 1,000,000.");
        }
        if (maxDailyAmount < 0) {
            throw ApiException.badRequest("invalid_policy", "maxDailyAmount cannot be negative.");
        }
        List<PolicyRule> normalized = validateAndNormalize(workspaceId, rules);

        Integer maxVersion = jdbc.sql("SELECT COALESCE(MAX(version), 0) FROM policies WHERE workspace_id = :ws")
                .param("ws", workspaceId)
                .query(Integer.class)
                .single();
        int nextVersion = (maxVersion == null ? 0 : maxVersion) + 1;

        jdbc.sql("UPDATE policies SET active = FALSE WHERE workspace_id = :ws AND active = TRUE")
                .param("ws", workspaceId)
                .update();

        String id = Ids.uuid();
        OffsetDateTime now = Ids.now();
        String rulesJson;
        try {
            rulesJson = mapper.writeValueAsString(normalized);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        jdbc.sql("""
                        INSERT INTO policies (id, workspace_id, name, version, active, require_intent_check,
                                              max_actions_per_day, max_daily_amount, rules, created_at, created_by)
                        VALUES (:id, :ws, :name, :version, TRUE, :intent, :maxActions, :maxAmount, :rules, :at, :by)
                        """)
                .param("id", id)
                .param("ws", workspaceId)
                .param("name", name.trim())
                .param("version", nextVersion)
                .param("intent", requireIntentCheck)
                .param("maxActions", maxActionsPerDay)
                .param("maxAmount", maxDailyAmount)
                .param("rules", rulesJson)
                .param("at", now)
                .param("by", userId)
                .update();

        // Bind every agent that previously used an active policy to the new version.
        jdbc.sql("""
                        UPDATE agent_policies SET policy_id = :newId
                        WHERE workspace_id = :ws
                          AND (policy_id IS NULL OR policy_id IN (SELECT id FROM policies WHERE workspace_id = :ws))
                        """)
                .param("newId", id)
                .param("ws", workspaceId)
                .update();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("policyId", id);
        payload.put("name", name.trim());
        payload.put("version", nextVersion);
        payload.put("requireIntentCheck", requireIntentCheck);
        payload.put("maxActionsPerDay", maxActionsPerDay);
        payload.put("maxDailyAmount", maxDailyAmount);
        payload.put("ruleCount", normalized.size());
        audit.log(workspaceId, "policy.updated", payload);

        return requireById(workspaceId, id);
    }

    public PolicyRow requireById(String workspaceId, String id) {
        return jdbc.sql("""
                        SELECT id, workspace_id, name, version, active, require_intent_check,
                               max_actions_per_day, max_daily_amount, rules, created_at, created_by
                        FROM policies WHERE workspace_id = :ws AND id = :id
                        """)
                .param("ws", workspaceId)
                .param("id", id)
                .query((rs, rowNum) -> mapRow(rs))
                .optional()
                .orElseThrow(() -> ApiException.notFound("policy_not_found", "Policy not found."));
    }

    /**
     * Deterministic evaluation. DENY wins over ASK, which wins over ALLOW; default is DENY.
     */
    public Decision evaluate(PolicyRow policy, String toolName, Map<String, Object> args, Actor actor) {
        List<PolicyRule> matchedAllows = new ArrayList<>();
        List<PolicyRule> matchedAsks = new ArrayList<>();
        List<PolicyRule> matchedDenies = new ArrayList<>();

        for (PolicyRule rule : policy.rules()) {
            if (!ruleAppliesToTool(rule, toolName)) {
                continue;
            }
            if (!conditionsMatch(rule, toolName, args, actor)) {
                continue;
            }
            switch (rule.effect()) {
                case "DENY" -> matchedDenies.add(rule);
                case "ASK" -> matchedAsks.add(rule);
                case "ALLOW" -> matchedAllows.add(rule);
                default -> {
                }
            }
        }
        if (!matchedDenies.isEmpty()) {
            PolicyRule rule = matchedDenies.get(0);
            return new Decision("DENY", rule.id(), rule.name(), "Denied by policy rule: " + rule.name());
        }
        if (!matchedAsks.isEmpty()) {
            PolicyRule rule = matchedAsks.get(0);
            return new Decision("ASK", rule.id(), rule.name(), "Human approval required by policy rule: " + rule.name());
        }
        if (!matchedAllows.isEmpty()) {
            PolicyRule rule = matchedAllows.get(0);
            return new Decision("ALLOW", rule.id(), rule.name(), "Allowed by policy rule: " + rule.name());
        }
        return new Decision("DENY", null, null, "No policy rule permits this action (default deny).");
    }

    public void validateConditionExpression(String condition) {
        if (condition == null || condition.isBlank()) {
            throw ApiException.badRequest("invalid_policy", "Condition cannot be blank.");
        }
        try {
            parser.parseExpression(condition);
        } catch (Exception e) {
            throw ApiException.badRequest("invalid_policy", "Invalid condition expression: " + condition);
        }
    }

    public List<PolicyRule> validateDraftRules(String workspaceId, List<PolicyRule> rules) {
        return validateAndNormalize(workspaceId, rules);
    }

    private List<PolicyRule> validateAndNormalize(String workspaceId, List<PolicyRule> rules) {
        if (rules == null || rules.isEmpty()) {
            throw ApiException.badRequest("invalid_policy", "At least one rule is required.");
        }
        if (rules.size() > MAX_RULES) {
            throw ApiException.badRequest("invalid_policy", "Too many rules (max " + MAX_RULES + ").");
        }
        Set<String> existingTools = new HashSet<>(jdbc.sql("SELECT name FROM tools WHERE workspace_id = :ws")
                .param("ws", workspaceId)
                .query(String.class)
                .list());
        Set<String> ids = new HashSet<>();
        List<PolicyRule> normalized = new ArrayList<>();
        for (PolicyRule rule : rules) {
            if (rule == null) {
                throw ApiException.badRequest("invalid_policy", "Rule cannot be null.");
            }
            String name = rule.name() == null ? "" : rule.name().trim();
            if (name.isEmpty()) {
                throw ApiException.badRequest("invalid_policy", "Every rule needs a name.");
            }
            String effect = rule.effect() == null ? "" : rule.effect().trim().toUpperCase();
            if (!EFFECTS.contains(effect)) {
                throw ApiException.badRequest("invalid_policy", "Rule '" + name + "' has an unsupported effect. Use ALLOW, ASK or DENY.");
            }
            List<String> tools = rule.tools() == null ? List.of() : rule.tools().stream()
                    .map(t -> t == null ? "" : t.trim())
                    .filter(t -> !t.isEmpty())
                    .toList();
            for (String tool : tools) {
                if (!existingTools.contains(tool)) {
                    throw ApiException.badRequest("invalid_policy", "Rule '" + name + "' references unknown tool: " + tool);
                }
            }
            List<String> conditions = rule.conditions() == null ? List.of() : rule.conditions().stream()
                    .map(c -> c == null ? "" : c.trim())
                    .filter(c -> !c.isEmpty())
                    .toList();
            for (String condition : conditions) {
                validateConditionExpression(condition);
            }
            String id = rule.id() == null || rule.id().isBlank() ? "rule-" + Ids.uuid().substring(0, 8) : rule.id().trim();
            if (!ids.add(id)) {
                id = "rule-" + Ids.uuid().substring(0, 8);
                ids.add(id);
            }
            normalized.add(new PolicyRule(id, name, effect, tools, conditions));
        }
        return normalized;
    }

    private boolean ruleAppliesToTool(PolicyRule rule, String toolName) {
        return rule.tools() == null || rule.tools().isEmpty() || rule.tools().contains(toolName);
    }

    private boolean conditionsMatch(PolicyRule rule, String toolName, Map<String, Object> args, Actor actor) {
        if (rule.conditions() == null || rule.conditions().isEmpty()) {
            return true;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("args", args == null ? Map.of() : args);
        root.put("tool", Map.of("name", toolName));
        root.put("actor", Map.of("agentId", actor.agentId(), "agentName", actor.agentName()));
        root.put("principal", Map.of("userId", actor.userId()));
        SimpleEvaluationContext context = SimpleEvaluationContext
                .forPropertyAccessors(new MapAccessor())
                .build();
        for (String condition : rule.conditions()) {
            try {
                Boolean value = parser.parseExpression(condition).getValue(context, root, Boolean.class);
                if (!Boolean.TRUE.equals(value)) {
                    return false;
                }
            } catch (Exception e) {
                // A condition that cannot be evaluated against this call (for example a missing argument) is not matched.
                return false;
            }
        }
        return true;
    }

    private PolicyRow mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        List<PolicyRule> rules;
        try {
            rules = mapper.readValue(rs.getString("rules"), new TypeReference<List<PolicyRule>>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored policy rules are invalid JSON", e);
        }
        return new PolicyRow(
                rs.getString("id"),
                rs.getString("workspace_id"),
                rs.getString("name"),
                rs.getInt("version"),
                rs.getBoolean("active"),
                rs.getBoolean("require_intent_check"),
                rs.getInt("max_actions_per_day"),
                rs.getDouble("max_daily_amount"),
                rules,
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getString("created_by"));
    }

    public record PolicyRule(String id, String name, String effect, List<String> tools, List<String> conditions) {
    }

    public record PolicyRow(String id, String workspaceId, String name, int version, boolean active,
                            boolean requireIntentCheck, int maxActionsPerDay, double maxDailyAmount,
                            List<PolicyRule> rules, OffsetDateTime createdAt, String createdBy) {
    }

    public record Decision(String effect, String ruleId, String ruleName, String reason) {
    }

    public record Actor(String agentId, String agentName, String userId) {
    }
}
