package dev.auctora.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Drafts a policy from natural language, always validates it against the workspace's tool registry and
 * dry-runs representative calls. Never writes to the database: a human must review the draft and publish
 * it through {@link PolicyService#update}. Uses BYOK LLM when configured and a deterministic heuristic
 * fallback otherwise (zero-key mode).
 */
@Service
public class PolicyCopilotService {
    private static final Pattern AMOUNT = Pattern.compile("\\$?\\s*(\\d+(?:\\.\\d+)?)");

    private final PolicyService policies;
    private final ToolService tools;
    private final LlmService llm;
    private final ObjectMapper mapper;

    public PolicyCopilotService(PolicyService policies, ToolService tools, LlmService llm, ObjectMapper mapper) {
        this.policies = policies;
        this.tools = tools;
        this.llm = llm;
        this.mapper = mapper;
    }

    public Suggestion suggest(String workspaceId, String description) {
        if (description == null || description.isBlank()) {
            throw ApiException.badRequest("invalid_description", "Describe the policy you want to draft.");
        }
        if (description.length() > 2000) {
            throw ApiException.badRequest("invalid_description", "Description must be at most 2000 characters.");
        }
        String text = description.trim();
        boolean useLlm = llm.isConfigured(workspaceId);
        Draft draft = useLlm ? llmDraft(workspaceId, text) : heuristicDraft(workspaceId, text);
        List<PolicyService.PolicyRule> validRules = policies.validateDraftRules(workspaceId, draft.rules());
        PolicyService.PolicyRow preview = new PolicyService.PolicyRow(
                "draft", workspaceId, draft.name(), 0, false, draft.requireIntentCheck(),
                draft.maxActionsPerDay(), draft.maxDailyAmount(), validRules,
                OffsetDateTime.now(), "copilot");
        List<Map<String, Object>> samples = dryRun(workspaceId, preview);
        return new Suggestion(useLlm ? "llm" : "heuristic", text,
                new Draft(draft.name(), draft.requireIntentCheck(), draft.maxActionsPerDay(),
                        draft.maxDailyAmount(), validRules),
                samples,
                List.of("Draft only - nothing was saved or executed. Review the dry-run results, then publish "
                        + "deliberately with PUT /api/workspaces/{workspaceId}/policy."));
    }

    private Draft llmDraft(String workspaceId, String description) {
        List<String> names = tools.rows(workspaceId).stream().map(ToolService.ToolRow::name).toList();
        String system = """
                You draft Auctora delegated-authority policies. Return ONLY a JSON object (no markdown)
                with fields: name (string), requireIntentCheck (boolean), maxActionsPerDay (integer),
                maxDailyAmount (number), rules (array of {name, effect, tools, conditions}).
                effect must be ALLOW, ASK or DENY; tools must be a subset of the registry;
                conditions are boolean SpEL expressions over args.* such as "args.amount <= 100".
                Default is deny; write tools should require intent checks. Never invent tool names.
                Registry: """ + String.join(", ", names);
        String response = llm.complete(workspaceId, system, "Draft a policy for: " + description);
        String cleaned = response.trim().replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "");
        try {
            JsonNode node = mapper.readTree(cleaned);
            String name = node.path("name").asText("Copilot draft");
            if (name.isBlank()) name = "Copilot draft";
            if (name.length() > 160) name = name.substring(0, 160);
            List<PolicyService.PolicyRule> rules = new ArrayList<>();
            for (JsonNode rule : node.path("rules")) {
                String ruleName = rule.path("name").asText("rule");
                rules.add(new PolicyService.PolicyRule(
                        rule.path("id").asText("rule-copilot-" + (rules.size() + 1)),
                        ruleName,
                        rule.path("effect").asText().toUpperCase(),
                        textList(rule.path("tools")),
                        textList(rule.path("conditions"))));
            }
            return new Draft(name, node.path("requireIntentCheck").asBoolean(true),
                    node.path("maxActionsPerDay").asInt(500),
                    node.path("maxDailyAmount").asDouble(1000.0), rules);
        } catch (Exception ex) {
            throw ApiException.badRequest("invalid_policy_suggestion",
                    "The LLM response was not a valid policy draft. Please try again.");
        }
    }

    private Draft heuristicDraft(String workspaceId, String description) {
        String lower = description.toLowerCase();
        List<ToolService.ToolRow> rows = tools.rows(workspaceId);
        List<String> reads = rows.stream().filter(r -> "READ".equals(r.category()))
                .map(ToolService.ToolRow::name).toList();
        List<String> writes = rows.stream().filter(r -> "WRITE".equals(r.category()))
                .map(ToolService.ToolRow::name).toList();
        List<PolicyService.PolicyRule> rules = new ArrayList<>();
        if (!reads.isEmpty()) {
            rules.add(new PolicyService.PolicyRule("rule-read", "Read-only lookups", "ALLOW", reads, List.of()));
        }
        double amount = 100;
        Matcher matcher = AMOUNT.matcher(description);
        if (matcher.find()) {
            try {
                amount = Double.parseDouble(matcher.group(1));
            } catch (NumberFormatException ignored) {
                // keep default
            }
        }
        if (!writes.isEmpty()) {
            boolean blockWrites = lower.contains("no refund") || lower.contains("no writes")
                    || lower.contains("block all") || lower.contains("read-only") || lower.contains("read only");
            if (blockWrites) {
                rules.add(new PolicyService.PolicyRule("rule-write-deny", "Block writes", "DENY", writes, List.of()));
            } else if (amount > 0) {
                rules.add(new PolicyService.PolicyRule("rule-write-small", "Small writes allowed", "ALLOW", writes,
                        List.of("args.amount <= " + amount)));
                double askMax = amount * 5;
                rules.add(new PolicyService.PolicyRule("rule-write-ask", "Larger writes need approval", "ASK", writes,
                        List.of("args.amount > " + amount + " && args.amount <= " + askMax)));
                rules.add(new PolicyService.PolicyRule("rule-write-cap", "Hard amount cap", "DENY", writes,
                        List.of("args.amount > " + askMax)));
            } else {
                rules.add(new PolicyService.PolicyRule("rule-write-ask", "Writes need approval", "ASK", writes,
                        List.of()));
            }
        }
        String name = "Copilot draft: " + (description.length() > 120 ? description.substring(0, 120) : description);
        return new Draft(name, true, 500, Math.max(1000.0, amount * 5), rules);
    }

    private List<Map<String, Object>> dryRun(String workspaceId, PolicyService.PolicyRow preview) {
        List<Map<String, Object>> samples = new ArrayList<>();
        List<ToolService.ToolRow> rows = tools.rows(workspaceId);
        for (ToolService.ToolRow tool : rows) {
            Map<String, Object> args = switch (tool.name()) {
                case "billing.get_order" -> Map.of("orderId", "1042");
                case "crm.get_customer" -> Map.of("customerId", "CUS-1001");
                case "kb.search_ticket" -> Map.of("query", "refund status");
                case "billing.issue_refund" -> Map.of("orderId", "1042", "amount", 40, "reason", "dry run");
                default -> Map.of();
            };
            samples.add(evaluate(preview, workspaceId, tool.name(), args));
        }
        if (rows.stream().anyMatch(r -> "billing.issue_refund".equals(r.name()))) {
            samples.add(evaluate(preview, workspaceId, "billing.issue_refund",
                    Map.of("orderId", "1042", "amount", 250, "reason", "dry run")));
            samples.add(evaluate(preview, workspaceId, "billing.issue_refund",
                    Map.of("orderId", "1042", "amount", 5000, "reason", "dry run")));
        }
        return samples;
    }

    private Map<String, Object> evaluate(PolicyService.PolicyRow preview, String workspaceId,
                                         String tool, Map<String, Object> args) {
        PolicyService.Decision decision = policies.evaluate(preview, tool, args,
                new PolicyService.Actor("preview-agent", "Copilot preview", "copilot"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tool", tool);
        out.put("args", args);
        out.put("effect", decision.effect());
        out.put("ruleId", decision.ruleId());
        out.put("reason", decision.reason());
        try {
            boolean write = "WRITE".equals(tools.byName(workspaceId, tool).category());
            out.put("intentCheckApplies", preview.requireIntentCheck() && "ALLOW".equals(decision.effect()) && write);
        } catch (ApiException ignored) {
            out.put("intentCheckApplies", false);
        }
        return out;
    }

    private static List<String> textList(JsonNode array) {
        List<String> values = new ArrayList<>();
        if (array.isArray()) {
            array.forEach(n -> values.add(n.asText()));
        }
        return values;
    }

    public record Draft(String name, boolean requireIntentCheck, int maxActionsPerDay, double maxDailyAmount,
                        List<PolicyService.PolicyRule> rules) {
    }

    public record Suggestion(String engine, String description, Draft draft,
                             List<Map<String, Object>> dryRun, List<String> notes) {
    }
}
