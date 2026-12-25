package dev.auctora.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jwt.JWTClaimsSet;
import dev.auctora.common.ApiException;
import dev.auctora.common.CanonicalJson;
import dev.auctora.common.Ids;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The single enforcement pipeline. Every tool call — REST gateway, MCP gateway, or Playground —
 * flows through here: token checks, tenant resolution, argument validation, deterministic policy,
 * daily limits, Intent Guard, credential brokering, execution and hash-chained audit.
 */
@Service
public class ActionService {
    private final JdbcClient jdbc;
    private final JwtService jwtService;
    private final TokenService tokenService;
    private final ToolService toolService;
    private final PolicyService policyService;
    private final UsageService usageService;
    private final CredentialService credentialService;
    private final IntentGuardService intentGuardService;
    private final AuditService auditService;
    private final PolicyShadowService shadowService;
    private final dev.auctora.oauth.OAuthBroker oauthBroker;
    private final EventBus eventBus;
    private final ObjectMapper mapper;
    private final dev.auctora.config.InstanceSettingsService settings;

    public ActionService(JdbcClient jdbc, JwtService jwtService, TokenService tokenService, ToolService toolService,
                         PolicyService policyService, UsageService usageService, CredentialService credentialService,
                         IntentGuardService intentGuardService, AuditService auditService,
                         PolicyShadowService shadowService, dev.auctora.oauth.OAuthBroker oauthBroker,
                         EventBus eventBus,
                         ObjectMapper mapper, dev.auctora.config.InstanceSettingsService settings) {
        this.jdbc = jdbc;
        this.jwtService = jwtService;
        this.tokenService = tokenService;
        this.toolService = toolService;
        this.policyService = policyService;
        this.usageService = usageService;
        this.credentialService = credentialService;
        this.intentGuardService = intentGuardService;
        this.auditService = auditService;
        this.shadowService = shadowService;
        this.oauthBroker = oauthBroker;
        this.eventBus = eventBus;
        this.mapper = mapper;
        this.settings = settings;
    }

    // ------------------------------------------------------------------ token verification

    public GatewayClaims verifyAgentToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw ApiException.unauthorized("missing_token", "An agent bearer token is required.");
        }
        JWTClaimsSet claims;
        try {
            claims = jwtService.parse(rawToken.trim());
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw ApiException.unauthorized("invalid_token", "Token is malformed or invalid.");
        }
        if (!JwtService.TYPE_AGENT.equals(stringClaim(claims, "typ"))) {
            throw ApiException.unauthorized("invalid_token", "An agent access token is required.");
        }
        String jti = claims.getJWTID();
        if (jti == null) {
            throw ApiException.unauthorized("invalid_token", "Token is missing its identifier.");
        }
        TokenService.TokenRecord record = tokenService.findToken(jti);
        if (!"ACTIVE".equals(record.status()) || !"ACTIVE".equals(record.familyStatus())) {
            throw ApiException.unauthorized("token_revoked", "This token or its token family has been revoked.");
        }
        OffsetDateTime now = Ids.now();
        if (record.expiresAt().isBefore(now)) {
            throw ApiException.unauthorized("token_expired", "Token has expired.");
        }
        tokenService.verifyDelegationChain(record, now);
        if (!record.workspaceId().equals(stringClaim(claims, "workspace_id"))) {
            throw ApiException.unauthorized("invalid_token", "Token tenant does not match.");
        }
        AgentState agent = jdbc.sql("SELECT id, name, status FROM agents WHERE workspace_id = :ws AND id = :agent")
                .param("ws", record.workspaceId())
                .param("agent", record.agentId())
                .query((rs, rowNum) -> new AgentState(rs.getString("id"), rs.getString("name"), rs.getString("status")))
                .optional()
                .orElseThrow(() -> ApiException.unauthorized("invalid_token", "The agent for this token no longer exists."));
        if (!"ACTIVE".equals(agent.status())) {
            throw ApiException.forbidden("agent_disabled", "This agent has been disabled. Its authority is revoked.");
        }
        String intentText = null;
        if (record.intentId() != null) {
            intentText = jdbc.sql("SELECT text FROM intents WHERE workspace_id = :ws AND id = :id")
                    .param("ws", record.workspaceId())
                    .param("id", record.intentId())
                    .query(String.class)
                    .optional()
                    .orElse(null);
        }
        return new GatewayClaims(jti, record.familyId(), record.workspaceId(), agent.id(), agent.name(),
                record.subjectUserId(), record.intentId(), intentText, record.expiresAt());
    }

    private static String stringClaim(JWTClaimsSet claims, String name) {
        try {
            return claims.getStringClaim(name);
        } catch (java.text.ParseException e) {
            throw ApiException.unauthorized("invalid_token", "Token claim '" + name + "' is invalid.");
        }
    }

    // ------------------------------------------------------------------ pipeline

    public ActionOutcome execute(String rawToken, String toolName, Map<String, Object> arguments, boolean scriptedIntent) {
        GatewayClaims claims = verifyAgentToken(rawToken);
        return execute(claims, toolName, arguments, scriptedIntent);
    }

    public ActionOutcome execute(GatewayClaims claims, String toolName, Map<String, Object> arguments,
                                 boolean scriptedIntent) {
        long started = System.currentTimeMillis();
        if (toolName == null || toolName.isBlank()) {
            throw ApiException.badRequest("invalid_request", "A tool name is required.");
        }
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        String ws = claims.workspaceId();

        // Resolve tool (tenant-scoped) and validate arguments.
        ToolService.ToolRow tool = toolService.byName(ws, toolName.trim());
        toolService.validateArguments(tool, args);

        Map<String, Object> requested = baseActionPayload(claims, tool, args);
        String requestedAuditId = auditService.log(ws, "action.requested", requested);

        if (!tool.enabled()) {
            return deny(claims, tool, args, null, "tool_disabled", "This tool is disabled in this workspace.", requestedAuditId, null);
        }

        // Deterministic policy (default deny).
        PolicyService.PolicyRow policy = policyService.activeForAgent(ws, claims.agentId()).orElse(null);
        if (policy == null) {
            return deny(claims, tool, args, null, "no_policy", "No active policy is bound to this agent (default deny).", requestedAuditId, null);
        }
        PolicyService.Actor actor = new PolicyService.Actor(claims.agentId(), claims.agentName(), claims.userId());
        PolicyService.Decision decision = policyService.evaluate(policy, tool.name(), args, actor);

        Map<String, Object> policyPayload = new LinkedHashMap<>();
        policyPayload.put("policyId", policy.id());
        policyPayload.put("policyName", policy.name());
        policyPayload.put("version", policy.version());
        policyPayload.put("effect", decision.effect());
        policyPayload.put("ruleId", decision.ruleId());
        policyPayload.put("ruleName", decision.ruleName());
        policyPayload.put("reason", decision.reason());
        policyPayload.put("tool", tool.name());
        policyPayload.put("actionAuditId", requestedAuditId);
        auditService.log(ws, "policy.decided", policyPayload);
        // Observational only: shadow policy results are recorded, never enforced.
        shadowService.evaluate(ws, tool.name(), args, actor, decision.effect());

        if ("DENY".equals(decision.effect())) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("tool", tool.name());
            p.put("policyId", policy.id());
            p.put("policyVersion", policy.version());
            p.put("ruleId", decision.ruleId());
            p.put("reasonCode", "policy_denied");
            p.put("reason", decision.reason());
            p.put("latencyMs", elapsed(started));
            String receipt = auditService.log(ws, "action.denied", p);
            return new ActionOutcome("DENY", tool.name(), tool.title(), null, decision.reason(), decision.ruleId(),
                    decision.ruleName(), policy.id(), String.valueOf(policy.version()), null, null, null, receipt, null, null);
        }

        if ("ASK".equals(decision.effect())) {
            PendingApproval pending = createApproval(claims, tool, args, policy, decision.ruleId(), decision.ruleName(),
                    decision.reason(), null, requestedAuditId);
            return new ActionOutcome("ASK", tool.name(), tool.title(), null, pending.reason(), decision.ruleId(),
                    decision.ruleName(), policy.id(), String.valueOf(policy.version()), pending.approvalId(),
                    "PENDING", pending.expiresAt(), pending.receiptId(), null, null);
        }

        // ALLOW at the deterministic layer. Now stateful limits.
        UsageService.LimitCheck limit = usageService.checkLimits(ws, claims.agentId(), policy, args);
        if (!limit.ok()) {
            return deny(claims, tool, args, policy, "limit_exceeded", limit.message(), requestedAuditId, null);
        }

        // Intent Guard: applies to write/high-impact tools when the policy requires it.
        IntentInfo intentInfo = null;
        if (policy.requireIntentCheck() && "WRITE".equals(tool.category())) {
            IntentGuardService.GuardResult guard = intentGuardService.evaluate(ws, claims.agentId(), claims.agentName(),
                    claims.userId(), claims.intentText(), tool, args, scriptedIntent);
            intentInfo = new IntentInfo(guard.verdict(), guard.reason(), guard.confidence(), guard.flags(),
                    guard.engine(), guard.mode(), guard.runId());
            Map<String, Object> intentPayload = new LinkedHashMap<>();
            intentPayload.put("aiRunId", guard.runId());
            intentPayload.put("tool", tool.name());
            intentPayload.put("intentId", claims.intentId());
            intentPayload.put("intent", truncate(claims.intentText(), 600));
            intentPayload.put("verdict", guard.verdict());
            intentPayload.put("confidence", guard.confidence());
            intentPayload.put("reason", guard.reason());
            intentPayload.put("flags", guard.flags());
            intentPayload.put("engine", guard.engine());
            intentPayload.put("mode", guard.mode());
            intentPayload.put("policyVersion", policy.version());
            intentPayload.put("actionAuditId", requestedAuditId);
            auditService.log(ws, "intent.evaluated", intentPayload);

            if ("DENY".equals(guard.verdict())) {
                return deny(claims, tool, args, policy, "intent_denied", guard.reason(), requestedAuditId, intentInfo);
            }
            if ("ESCALATE".equals(guard.verdict())) {
                PendingApproval pending = createApproval(claims, tool, args, policy, null, null,
                        "Intent Guard escalated this action: " + guard.reason(), intentInfo, requestedAuditId);
                return new ActionOutcome("ASK", tool.name(), tool.title(), null, pending.reason(), null, null,
                        policy.id(), String.valueOf(policy.version()), pending.approvalId(), "PENDING",
                        pending.expiresAt(), pending.receiptId(), intentInfo, null);
            }
        }

        // Execute with brokered credential (decrypted only at egress).
        return executeTool(claims, tool, args, policy, requestedAuditId, null, intentInfo, started);
    }

    private ActionOutcome executeTool(GatewayClaims claims, ToolService.ToolRow tool, Map<String, Object> args,
                                      PolicyService.PolicyRow policy, String requestedAuditId, String approvalId,
                                      IntentInfo intentInfo, long started) {
        String ws = claims.workspaceId();
        String credential = null;
        if (tool.credentialId() != null) {
            credential = oauthBroker.resolveForTool(ws, tool.credentialId());
            Map<String, Object> credPayload = new LinkedHashMap<>();
            credPayload.put("credentialId", tool.credentialId());
            credPayload.put("tool", tool.name());
            credPayload.put("approvalId", approvalId);
            auditService.log(ws, "credential.used", credPayload);
        }
        Object result;
        try {
            result = toolService.execute(tool, args, credential);
        } catch (ApiException e) {
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put("tool", tool.name());
            failed.put("code", e.getCode());
            failed.put("message", e.getMessage());
            failed.put("approvalId", approvalId);
            failed.put("latencyMs", elapsed(started));
            auditService.log(ws, "action.failed", failed);
            throw e;
        }
        usageService.record(ws, claims.agentId(), args);
        String resultJson = toJson(result);
        Map<String, Object> executed = new LinkedHashMap<>();
        executed.put("tool", tool.name());
        executed.put("toolId", tool.id());
        executed.put("decision", "ALLOW");
        executed.put("agentId", claims.agentId());
        executed.put("agentName", claims.agentName());
        executed.put("principalUserId", claims.userId());
        executed.put("policyId", policy.id());
        executed.put("policyVersion", policy.version());
        executed.put("approvalId", approvalId);
        executed.put("credentialId", tool.credentialId());
        executed.put("outcomeHash", CanonicalJson.sha256Hex(resultJson));
        executed.put("latencyMs", elapsed(started));
        executed.put("actionAuditId", requestedAuditId);
        if (intentInfo != null) {
            executed.put("intentVerdict", intentInfo.verdict());
            executed.put("aiRunId", intentInfo.runId());
        }
        String receipt = auditService.log(ws, "action.executed", executed);
        return new ActionOutcome("ALLOW", tool.name(), tool.title(), result, null, null, null, policy.id(),
                String.valueOf(policy.version()), approvalId, null, null, receipt, intentInfo, null);
    }

    private ActionOutcome deny(GatewayClaims claims, ToolService.ToolRow tool, Map<String, Object> args,
                               PolicyService.PolicyRow policy, String reasonCode, String reason,
                               String requestedAuditId, IntentInfo intentInfo) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tool", tool.name());
        p.put("reasonCode", reasonCode);
        p.put("reason", reason);
        p.put("policyId", policy == null ? null : policy.id());
        p.put("policyVersion", policy == null ? null : policy.version());
        p.put("actionAuditId", requestedAuditId);
        if (intentInfo != null) {
            p.put("intentVerdict", intentInfo.verdict());
            p.put("aiRunId", intentInfo.runId());
        }
        String receipt = auditService.log(claims.workspaceId(), "action.denied", p);
        return new ActionOutcome("DENY", tool.name(), tool.title(), null, reason, null, null,
                policy == null ? null : policy.id(), policy == null ? null : String.valueOf(policy.version()),
                null, null, null, receipt, intentInfo, null);
    }

    private PendingApproval createApproval(GatewayClaims claims, ToolService.ToolRow tool, Map<String, Object> args,
                                           PolicyService.PolicyRow policy, String ruleId, String ruleName, String reason,
                                           IntentInfo intentInfo, String requestedAuditId) {
        String ws = claims.workspaceId();
        String id = Ids.uuid();
        OffsetDateTime now = Ids.now();
        OffsetDateTime expiresAt = now.plusSeconds(settings.get().approvalTtlSeconds());
        String argsJson = toJson(args);
        String actionHash = CanonicalJson.actionHash(ws, claims.agentId(), tool.id(), tool.name(), args,
                policy.id(), policy.version(), claims.jti());
        String title = approvalTitle(tool, args);
        jdbc.sql("""
                        INSERT INTO approval_requests (id, workspace_id, agent_id, tool_id, tool_name, args_json, action_hash,
                                                       title, reason, intent_text, intent_verdict, intent_reason, policy_id,
                                                       token_jti, status, requested_by, created_at, expires_at)
                        VALUES (:id, :ws, :agent, :toolId, :toolName, :args, :hash, :title, :reason, :intent, :verdict,
                                :intentReason, :policyId, :jti, 'PENDING', :requestedBy, :at, :expires)
                        """)
                .param("id", id)
                .param("ws", ws)
                .param("agent", claims.agentId())
                .param("toolId", tool.id())
                .param("toolName", tool.name())
                .param("args", argsJson)
                .param("hash", actionHash)
                .param("title", title)
                .param("reason", reason)
                .param("intent", claims.intentText())
                .param("verdict", intentInfo == null ? null : intentInfo.verdict())
                .param("intentReason", intentInfo == null ? null : intentInfo.reason())
                .param("policyId", policy.id())
                .param("jti", claims.jti())
                .param("requestedBy", claims.userId())
                .param("at", now)
                .param("expires", expiresAt)
                .update();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approvalId", id);
        payload.put("title", title);
        payload.put("tool", tool.name());
        payload.put("toolId", tool.id());
        payload.put("arguments", args);
        payload.put("agentId", claims.agentId());
        payload.put("agentName", claims.agentName());
        payload.put("principalUserId", claims.userId());
        payload.put("intentId", claims.intentId());
        payload.put("intent", truncate(claims.intentText(), 600));
        payload.put("intentVerdict", intentInfo == null ? null : intentInfo.verdict());
        payload.put("intentReason", intentInfo == null ? null : intentInfo.reason());
        payload.put("aiRunId", intentInfo == null ? null : intentInfo.runId());
        payload.put("policyId", policy.id());
        payload.put("policyVersion", policy.version());
        payload.put("ruleId", ruleId);
        payload.put("ruleName", ruleName);
        payload.put("reason", reason);
        payload.put("actionHash", actionHash);
        payload.put("expiresAt", expiresAt.toString());
        payload.put("actionAuditId", requestedAuditId);
        String auditId = auditService.log(ws, "approval.requested", payload);

        eventBus.publishAfterCommit(ws, "approval.created", payload);
        eventBus.publishAfterCommit(ws, "audit.appended", Map.of("auditId", auditId, "type", "approval.requested"));
        return new PendingApproval(id, title, reason, expiresAt, auditId);
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> baseActionPayload(GatewayClaims claims, ToolService.ToolRow tool, Map<String, Object> args) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tool", tool.name());
        payload.put("toolId", tool.id());
        payload.put("arguments", args);
        payload.put("agentId", claims.agentId());
        payload.put("agentName", claims.agentName());
        payload.put("principalUserId", claims.userId());
        payload.put("agentChain", List.of(claims.agentId()));
        payload.put("jti", claims.jti());
        payload.put("familyId", claims.familyId());
        payload.put("intentId", claims.intentId());
        payload.put("intent", truncate(claims.intentText(), 600));
        return payload;
    }

    static String approvalTitle(ToolService.ToolRow tool, Map<String, Object> args) {
        if (args != null && args.get("amount") != null) {
            String amount = String.valueOf(args.get("amount"));
            Object order = args.get("orderId");
            if (order != null) {
                return "Refund $" + amount + " on order " + order;
            }
            return tool.title() + " — $" + amount;
        }
        return tool.title();
    }

    static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    private static long elapsed(long started) {
        return System.currentTimeMillis() - started;
    }

    public String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize JSON", e);
        }
    }

    public Map<String, Object> parseArgs(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return mapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored arguments are not valid JSON", e);
        }
    }

    private record AgentState(String id, String name, String status) {
    }

    private record PendingApproval(String approvalId, String title, String reason, OffsetDateTime expiresAt,
                                   String receiptId) {
    }

    public record GatewayClaims(String jti, String familyId, String workspaceId, String agentId, String agentName,
                                String userId, String intentId, String intentText, OffsetDateTime expiresAt) {
    }

    public record IntentInfo(String verdict, String reason, double confidence, List<String> flags, String engine,
                             String mode, String runId) {
    }

    public record ActionOutcome(String decision, String tool, String toolTitle, Object result, String reason,
                                String ruleId, String ruleName, String policyId, String policyVersion,
                                String approvalId, String approvalStatus, OffsetDateTime approvalExpiresAt,
                                String receiptId, IntentInfo intent, String error) {
    }
}
