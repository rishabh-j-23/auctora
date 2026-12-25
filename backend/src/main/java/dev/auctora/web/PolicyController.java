package dev.auctora.web;

import dev.auctora.config.AuthUser;
import dev.auctora.service.AccessService;
import dev.auctora.service.AgentService;
import dev.auctora.service.PolicyCopilotService;
import dev.auctora.service.PolicyService;
import dev.auctora.service.PolicyShadowService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}")
public class PolicyController {
    private final PolicyService policyService;
    private final AccessService accessService;
    private final AgentService agentService;
    private final dev.auctora.service.ToolService toolService;
    private final PolicyCopilotService copilot;
    private final PolicyShadowService shadow;

    public PolicyController(PolicyService policyService, AccessService accessService, AgentService agentService,
                            dev.auctora.service.ToolService toolService, PolicyCopilotService copilot,
                            PolicyShadowService shadow) {
        this.policyService = policyService;
        this.accessService = accessService;
        this.agentService = agentService;
        this.toolService = toolService;
        this.copilot = copilot;
        this.shadow = shadow;
    }

    @GetMapping("/policy")
    public PolicyService.PolicyRow active(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return policyService.requireActive(workspaceId);
    }

    @GetMapping("/policies")
    public List<PolicyService.PolicyRow> history(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return policyService.history(workspaceId);
    }

    @PutMapping("/policy")
    public PolicyService.PolicyRow update(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                          @RequestBody PolicyDraft draft) {
        accessService.requireAdmin(user.id(), workspaceId);
        return policyService.update(workspaceId, user.id(), draft.name(), Boolean.TRUE.equals(draft.requireIntentCheck()),
                draft.maxActionsPerDay() == null ? 500 : draft.maxActionsPerDay(),
                draft.maxDailyAmount() == null ? 1000.0 : draft.maxDailyAmount(), draft.rules());
    }

    /**
     * Dry-runs a proposed tool call against either the draft rules in the request or the active policy.
     * Nothing is executed and nothing is audited.
     */
    @PostMapping("/policy/test")
    public Map<String, Object> test(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                    @RequestBody TestRequest request) {
        accessService.requireMember(user.id(), workspaceId);
        if (request.tool() == null || request.tool().isBlank()) {
            throw dev.auctora.common.ApiException.badRequest("invalid_test", "Choose a tool to test.");
        }
        PolicyService.PolicyRow base = policyService.requireActive(workspaceId);
        List<PolicyService.PolicyRule> rules = request.rules() != null ? request.rules() : base.rules();
        boolean intentCheck = request.requireIntentCheck() != null ? request.requireIntentCheck() : base.requireIntentCheck();
        PolicyService.PolicyRow draft = new PolicyService.PolicyRow("draft", workspaceId,
                request.name() == null ? base.name() + " (draft)" : request.name(), base.version(), false, intentCheck,
                request.maxActionsPerDay() == null ? base.maxActionsPerDay() : request.maxActionsPerDay(),
                request.maxDailyAmount() == null ? base.maxDailyAmount() : request.maxDailyAmount(),
                rules, OffsetDateTime.now(), user.id());
        String agentId = request.agentId();
        if (agentId == null || agentId.isBlank()) {
            List<AgentService.AgentView> agents = agentService.list(workspaceId);
            agentId = agents.isEmpty() ? "preview-agent" : agents.get(0).id();
        }
        Map<String, Object> args = request.args() == null ? Map.of() : request.args();
        PolicyService.Decision decision = policyService.evaluate(draft, request.tool().trim(), args,
                new PolicyService.Actor(agentId, "Preview agent", user.id()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("effect", decision.effect());
        out.put("ruleId", decision.ruleId());
        out.put("ruleName", decision.ruleName());
        out.put("reason", decision.reason());
        boolean writeTool = false;
        try {
            writeTool = "WRITE".equals(toolService.byName(workspaceId, request.tool().trim()).category());
        } catch (dev.auctora.common.ApiException unknownTool) {
            // An unknown tool cannot have a registry category; the draft simply previews as a non-write call.
        }
        boolean intentCheckApplies = intentCheck && "ALLOW".equals(decision.effect()) && writeTool;
        out.put("intentCheckApplies", intentCheckApplies);
        List<String> notes = new ArrayList<>();
        if (intentCheckApplies) {
            notes.add("A deterministic ALLOW for a write tool would next go to the Intent Guard, which can only escalate to a human or deny.");
        }
        if ("ALLOW".equals(decision.effect()) && args.get("amount") instanceof Number) {
            notes.add("Daily and per-agent limits are enforced at call time after this rule decision.");
        }
        out.put("notes", notes);
        return out;
    }

    /** Drafts a validated policy from natural language with mandatory dry-runs; never saves or publishes. */
    @PostMapping("/policy/copilot")
    public PolicyCopilotService.Suggestion copilot(@AuthenticationPrincipal AuthUser user,
                                                   @PathVariable String workspaceId,
                                                   @RequestBody CopilotRequest request) {
        accessService.requireAdmin(user.id(), workspaceId);
        return copilot.suggest(workspaceId, request == null ? null : request.description());
    }

    /** Shadow mode: record how a draft policy would decide on real calls without enforcing it. */
    @GetMapping("/policy/shadow")
    public java.util.Optional<PolicyShadowService.ShadowConfig> shadow(
            @AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireMember(user.id(), workspaceId);
        return shadow.get(workspaceId);
    }

    @PutMapping("/policy/shadow")
    public PolicyShadowService.ShadowConfig updateShadow(
            @AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
            @RequestBody PolicyDraft draft) {
        accessService.requireAdmin(user.id(), workspaceId);
        PolicyService.PolicyRow row = new PolicyService.PolicyRow("shadow", workspaceId,
                draft.name() == null ? "Shadow draft" : draft.name(), 0, false,
                Boolean.TRUE.equals(draft.requireIntentCheck()),
                draft.maxActionsPerDay() == null ? 500 : draft.maxActionsPerDay(),
                draft.maxDailyAmount() == null ? 1000.0 : draft.maxDailyAmount(),
                draft.rules(), OffsetDateTime.now(), user.id());
        return shadow.configure(workspaceId, user.id(), row);
    }

    @DeleteMapping("/policy/shadow")
    public Map<String, Object> clearShadow(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        accessService.requireAdmin(user.id(), workspaceId);
        shadow.clear(workspaceId);
        return Map.of("cleared", true);
    }

    public record CopilotRequest(String description) {
    }

    public record PolicyDraft(String name, Boolean requireIntentCheck, Integer maxActionsPerDay, Double maxDailyAmount,
                              List<PolicyService.PolicyRule> rules) {
    }

    public record TestRequest(String tool, Map<String, Object> args, String agentId, String name,
                              Boolean requireIntentCheck, Integer maxActionsPerDay, Double maxDailyAmount,
                              List<PolicyService.PolicyRule> rules) {
    }
}
