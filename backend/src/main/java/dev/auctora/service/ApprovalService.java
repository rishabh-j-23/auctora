package dev.auctora.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import dev.auctora.common.CanonicalJson;
import dev.auctora.common.Ids;
import dev.auctora.oauth.OAuthBroker;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Human-in-the-loop approvals. A request is bound to the exact action hash, expires, can be decided
 * once, and on approval is re-validated and executed exactly once before the result is released.
 */
@Service
public class ApprovalService {
    private static final String SELECT = """
            SELECT a.id, a.workspace_id, a.agent_id, a.tool_id, a.tool_name, a.args_json, a.action_hash,
                   a.title, a.reason, a.intent_text, a.intent_verdict, a.intent_reason, a.policy_id,
                   a.token_jti, a.status, a.requested_by, a.decided_by, a.decided_at, a.decision_note,
                   a.result_json, a.created_at, a.expires_at,
                   p.version AS policy_version, ag.name AS agent_name,
                   ru.name AS requested_by_name, du.name AS decided_by_name
            FROM approval_requests a
            LEFT JOIN policies p ON p.id = a.policy_id
            LEFT JOIN agents ag ON ag.id = a.agent_id
            LEFT JOIN users ru ON ru.id = a.requested_by
            LEFT JOIN users du ON du.id = a.decided_by
            """;

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final AuditService audit;
    private final EventBus eventBus;
    private final ToolService toolService;
    private final PolicyService policyService;
    private final UsageService usageService;
    private final TokenService tokenService;
    private final OAuthBroker oauthBroker;

    public ApprovalService(JdbcClient jdbc, ObjectMapper mapper, AuditService audit, EventBus eventBus,
                           ToolService toolService, PolicyService policyService, UsageService usageService,
                           TokenService tokenService, OAuthBroker oauthBroker) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.audit = audit;
        this.eventBus = eventBus;
        this.toolService = toolService;
        this.policyService = policyService;
        this.usageService = usageService;
        this.tokenService = tokenService;
        this.oauthBroker = oauthBroker;
    }

    public List<ApprovalView> list(String workspaceId, String status) {
        expireStale(workspaceId);
        List<ApprovalView> rows;
        if (status == null || status.isBlank() || "ALL".equalsIgnoreCase(status)) {
            rows = jdbc.sql(SELECT + " WHERE a.workspace_id = :ws ORDER BY a.created_at DESC LIMIT 200")
                    .param("ws", workspaceId)
                    .query((rs, rowNum) -> mapRow(mapRowRaw(rs)))
                    .list();
        } else {
            rows = jdbc.sql(SELECT + " WHERE a.workspace_id = :ws AND a.status = :status ORDER BY a.created_at DESC LIMIT 200")
                    .param("ws", workspaceId)
                    .param("status", status.trim().toUpperCase())
                    .query((rs, rowNum) -> mapRow(mapRowRaw(rs)))
                    .list();
        }
        return rows;
    }

    public ApprovalView get(String workspaceId, String id) {
        expireStale(workspaceId);
        return mapRow(load(workspaceId, id));
    }

    /** Lazily marks overdue pending approvals as expired and emits events. */
    public void expireStale(String workspaceId) {
        OffsetDateTime now = Ids.now();
        List<Row> stale = jdbc.sql(SELECT + " WHERE a.workspace_id = :ws AND a.status = 'PENDING' AND a.expires_at < :now")
                .param("ws", workspaceId)
                .param("now", now)
                .query((rs, rowNum) -> mapRowRaw(rs))
                .list();
        for (Row row : stale) {
            int updated = jdbc.sql("""
                            UPDATE approval_requests
                            SET status = 'EXPIRED', decided_at = :now, decision_note = 'Expired before a decision was made.'
                            WHERE workspace_id = :ws AND id = :id AND status = 'PENDING'
                            """)
                    .param("now", now)
                    .param("ws", workspaceId)
                    .param("id", row.id())
                    .update();
            if (updated > 0) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("approvalId", row.id());
                payload.put("title", row.title());
                payload.put("agentId", row.agentId());
                payload.put("tool", row.toolName());
                payload.put("decision", "EXPIRED");
                payload.put("reason", "Approval request expired before a decision was made.");
                audit.log(workspaceId, "approval.decided", payload);
                eventBus.publish(workspaceId, "approval.decided",
                        Map.of("approvalId", row.id(), "status", "EXPIRED"));
            }
        }
    }

    @Transactional
    public ApprovalView decide(String workspaceId, String id, String userId, String userRole, boolean approve, String note) {
        if (!AccessService.isAdmin(userRole)) {
            throw ApiException.forbidden("admin_required", "Only workspace admins can decide approvals.");
        }
        expireStale(workspaceId);
        Row row = load(workspaceId, id);
        if (!"PENDING".equals(row.status())) {
            if (approve && ("APPROVED".equals(row.status()) || "EXECUTED".equals(row.status()))) {
                return mapRow(row);
            }
            if (!approve && List.of("DENIED", "EXPIRED", "CANCELLED").contains(row.status())) {
                return mapRow(row);
            }
            throw ApiException.conflict("approval_already_decided",
                    "This approval request is already " + row.status().toLowerCase() + ".");
        }
        OffsetDateTime now = Ids.now();
        if (row.expiresAt().isBefore(now)) {
            expireStale(workspaceId);
            throw ApiException.conflict("approval_expired", "This approval request has expired.");
        }
        String cleanNote = note == null ? null : note.trim();
        if (cleanNote != null && cleanNote.length() > 600) {
            cleanNote = cleanNote.substring(0, 600);
        }

        if (!approve) {
            int updated = jdbc.sql("""
                            UPDATE approval_requests
                            SET status = 'DENIED', decided_by = :by, decided_at = :at, decision_note = :note
                            WHERE workspace_id = :ws AND id = :id AND status = 'PENDING'
                            """)
                    .param("by", userId)
                    .param("at", now)
                    .param("note", cleanNote)
                    .param("ws", workspaceId)
                    .param("id", id)
                    .update();
            if (updated == 0) {
                throw ApiException.conflict("approval_already_decided", "This approval request was decided by someone else.");
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("approvalId", id);
            payload.put("title", row.title());
            payload.put("agentId", row.agentId());
            payload.put("tool", row.toolName());
            payload.put("decision", "DENIED");
            payload.put("decidedBy", userId);
            payload.put("note", cleanNote);
            payload.put("intentVerdict", row.intentVerdict());
            audit.log(workspaceId, "approval.decided", payload);
            ApprovalView view = mapRow(load(workspaceId, id));
            eventBus.publishAfterCommit(workspaceId, "approval.decided", Map.of("approvalId", id, "status", "DENIED"));
            return view;
        }

        // Transition PENDING -> APPROVED atomically; only one approver can win.
        int updated = jdbc.sql("""
                        UPDATE approval_requests
                        SET status = 'APPROVED', decided_by = :by, decided_at = :at, decision_note = :note
                        WHERE workspace_id = :ws AND id = :id AND status = 'PENDING'
                        """)
                .param("by", userId)
                .param("at", now)
                .param("note", cleanNote)
                .param("ws", workspaceId)
                .param("id", id)
                .update();
        if (updated == 0) {
            throw ApiException.conflict("approval_already_decided", "This approval request was decided by someone else.");
        }

        Map<String, Object> args = parseArgs(row.argsJson());
        String recomputed = CanonicalJson.actionHash(workspaceId, row.agentId(), row.toolId(), row.toolName(), args,
                row.policyId(), row.policyVersion(), row.tokenJti());
        if (!recomputed.equals(row.actionHash())) {
            throw ApiException.conflict("approval_tampered", "The stored action no longer matches its approval hash. The request was rejected.");
        }

        // Re-validate agent, token family and current policy before releasing execution.
        String recheckFailure = recheck(workspaceId, row, args);
        if (recheckFailure != null) {
            denyAfterRecheck(workspaceId, id, userId, now, recheckFailure, row);
            return mapRow(load(workspaceId, id));
        }

        Map<String, Object> decidedPayload = new LinkedHashMap<>();
        decidedPayload.put("approvalId", id);
        decidedPayload.put("title", row.title());
        decidedPayload.put("agentId", row.agentId());
        decidedPayload.put("tool", row.toolName());
        decidedPayload.put("decision", "APPROVED");
        decidedPayload.put("decidedBy", userId);
        decidedPayload.put("note", cleanNote);
        decidedPayload.put("intentVerdict", row.intentVerdict());
        decidedPayload.put("actionHash", row.actionHash());
        audit.log(workspaceId, "approval.decided", decidedPayload);

        ToolService.ToolRow tool = toolService.byId(workspaceId, row.toolId());
        String finalStatus;
        Map<String, Object> outcome = new LinkedHashMap<>();
        long started = System.currentTimeMillis();
        try {
            String credential = null;
            if (tool.credentialId() != null) {
                credential = oauthBroker.resolveForTool(workspaceId, tool.credentialId());
                Map<String, Object> credPayload = new LinkedHashMap<>();
                credPayload.put("credentialId", tool.credentialId());
                credPayload.put("tool", tool.name());
                credPayload.put("approvalId", id);
                audit.log(workspaceId, "credential.used", credPayload);
            }
            Object result = toolService.execute(tool, args, credential);
            usageService.record(workspaceId, row.agentId(), args);
            outcome.put("success", true);
            outcome.put("result", result);
            finalStatus = "EXECUTED";

            Map<String, Object> executed = new LinkedHashMap<>();
            executed.put("tool", tool.name());
            executed.put("toolId", tool.id());
            executed.put("decision", "ALLOW");
            executed.put("approvalId", id);
            executed.put("agentId", row.agentId());
            executed.put("agentName", row.agentName());
            executed.put("principalUserId", row.requestedBy());
            executed.put("policyId", row.policyId());
            executed.put("policyVersion", row.policyVersion());
            executed.put("credentialId", tool.credentialId());
            executed.put("outcomeHash", CanonicalJson.sha256Hex(mapper.writeValueAsString(result)));
            executed.put("latencyMs", System.currentTimeMillis() - started);
            audit.log(workspaceId, "action.executed", executed);
        } catch (ApiException e) {
            outcome.put("success", false);
            outcome.put("error", e.getCode());
            outcome.put("message", e.getMessage());
            finalStatus = "FAILED";
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put("tool", tool.name());
            failed.put("code", e.getCode());
            failed.put("message", e.getMessage());
            failed.put("approvalId", id);
            failed.put("latencyMs", System.currentTimeMillis() - started);
            audit.log(workspaceId, "action.failed", failed);
        } catch (Exception e) {
            outcome.put("success", false);
            outcome.put("error", "execution_error");
            outcome.put("message", "The tool failed unexpectedly.");
            finalStatus = "FAILED";
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put("tool", tool.name());
            failed.put("code", "execution_error");
            failed.put("message", "The tool failed unexpectedly.");
            failed.put("approvalId", id);
            audit.log(workspaceId, "action.failed", failed);
        }

        String resultJson = toJson(outcome);
        jdbc.sql("UPDATE approval_requests SET status = :status, result_json = :result WHERE workspace_id = :ws AND id = :id")
                .param("status", finalStatus)
                .param("result", resultJson)
                .param("ws", workspaceId)
                .param("id", id)
                .update();
        ApprovalView view = mapRow(load(workspaceId, id));
        eventBus.publishAfterCommit(workspaceId, "approval.decided", Map.of("approvalId", id, "status", finalStatus));
        eventBus.publishAfterCommit(workspaceId, "audit.appended", Map.of("type", "action.executed", "approvalId", id));
        return view;
    }

    private String recheck(String workspaceId, Row row, Map<String, Object> args) {
        TokenService.TokenRecord token;
        try {
            token = tokenService.findToken(row.tokenJti());
        } catch (ApiException e) {
            return "The agent's token is no longer recognized.";
        }
        if (!"ACTIVE".equals(token.familyStatus()) || "REVOKED".equals(token.status())) {
            return "The agent's token family was revoked before execution.";
        }
        OffsetDateTime now = Ids.now();
        if (token.expiresAt().isBefore(now)) {
            return "The agent's token expired before execution.";
        }
        try {
            tokenService.verifyDelegationChain(token, now);
        } catch (ApiException e) {
            return e.getMessage();
        }
        String agentStatus = jdbc.sql("SELECT status FROM agents WHERE workspace_id = :ws AND id = :id")
                .param("ws", workspaceId)
                .param("id", row.agentId())
                .query(String.class)
                .optional()
                .orElse(null);
        if (!"ACTIVE".equals(agentStatus)) {
            return "The agent is no longer active.";
        }
        ToolService.ToolRow tool;
        try {
            tool = toolService.byId(workspaceId, row.toolId());
        } catch (ApiException e) {
            return "The tool no longer exists.";
        }
        if (!tool.enabled()) {
            return "The tool was disabled before execution.";
        }
        PolicyService.PolicyRow policy = policyService.activeForAgent(workspaceId, row.agentId()).orElse(null);
        if (policy == null) {
            return "No active policy is bound to this agent anymore.";
        }
        PolicyService.Decision decision = policyService.evaluate(policy, tool.name(), args,
                new PolicyService.Actor(row.agentId(), row.agentName(), row.requestedBy()));
        if ("DENY".equals(decision.effect())) {
            return "The current policy denies this action: " + decision.reason();
        }
        UsageService.LimitCheck limit = usageService.checkLimits(workspaceId, row.agentId(), policy, args);
        if (!limit.ok()) {
            return limit.message();
        }
        return null;
    }

    private void denyAfterRecheck(String workspaceId, String approvalId, String userId, OffsetDateTime now,
                                  String reason, Row row) {
        jdbc.sql("""
                        UPDATE approval_requests
                        SET status = 'DENIED', decision_note = :note
                        WHERE workspace_id = :ws AND id = :id
                        """)
                .param("note", "Policy re-check failed before execution: " + reason)
                .param("ws", workspaceId)
                .param("id", approvalId)
                .update();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approvalId", approvalId);
        payload.put("title", row.title());
        payload.put("agentId", row.agentId());
        payload.put("tool", row.toolName());
        payload.put("decision", "DENIED");
        payload.put("decidedBy", userId);
        payload.put("reason", "Policy re-check failed: " + reason);
        audit.log(workspaceId, "approval.decided", payload);
        eventBus.publishAfterCommit(workspaceId, "approval.decided", Map.of("approvalId", approvalId, "status", "DENIED"));
    }

    private Row load(String workspaceId, String id) {
        return jdbc.sql(SELECT + " WHERE a.workspace_id = :ws AND a.id = :id")
                .param("ws", workspaceId)
                .param("id", id)
                .query((rs, rowNum) -> mapRowRaw(rs))
                .optional()
                .orElseThrow(() -> ApiException.notFound("approval_not_found", "Approval request not found."));
    }

    private Row mapRowRaw(ResultSet rs) throws SQLException {
        return new Row(
                rs.getString("id"),
                rs.getString("workspace_id"),
                rs.getString("agent_id"),
                rs.getString("tool_id"),
                rs.getString("tool_name"),
                rs.getString("args_json"),
                rs.getString("action_hash"),
                rs.getString("title"),
                rs.getString("reason"),
                rs.getString("intent_text"),
                rs.getString("intent_verdict"),
                rs.getString("intent_reason"),
                rs.getString("policy_id"),
                rs.getObject("policy_version", Integer.class),
                rs.getString("token_jti"),
                rs.getString("status"),
                rs.getString("requested_by"),
                rs.getString("decided_by"),
                rs.getObject("decided_at", OffsetDateTime.class),
                rs.getString("decision_note"),
                rs.getString("result_json"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("expires_at", OffsetDateTime.class),
                rs.getString("agent_name"),
                rs.getString("requested_by_name"),
                rs.getString("decided_by_name"));
    }

    private ApprovalView mapRow(Row row) {
        return new ApprovalView(
                row.id(), row.workspaceId(), row.agentId(), row.agentName(), row.toolId(), row.toolName(),
                readTree(row.argsJson()), row.actionHash(), row.title(), row.reason(), row.intentText(),
                row.intentVerdict(), row.intentReason(), row.policyId(), row.policyVersion(), row.tokenJti(),
                row.status(), row.requestedBy(), row.requestedByName(), row.decidedBy(), row.decidedByName(),
                row.decidedAt(), row.decisionNote(), readTree(row.resultJson()), row.createdAt(), row.expiresAt());
    }

    private JsonNode readTree(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            return mapper.createObjectNode().put("raw", json);
        }
    }

    private Map<String, Object> parseArgs(String json) {
        try {
            return mapper.readValue(json == null || json.isBlank() ? "{}" : json,
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                    });
        } catch (Exception e) {
            throw new IllegalStateException("Stored approval arguments are invalid", e);
        }
    }

    private String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private record Row(String id, String workspaceId, String agentId, String toolId, String toolName, String argsJson,
                       String actionHash, String title, String reason, String intentText, String intentVerdict,
                       String intentReason, String policyId, Integer policyVersion, String tokenJti, String status,
                       String requestedBy, String decidedBy, OffsetDateTime decidedAt, String decisionNote,
                       String resultJson, OffsetDateTime createdAt, OffsetDateTime expiresAt, String agentName,
                       String requestedByName, String decidedByName) {
    }

    public record ApprovalView(String id, String workspaceId, String agentId, String agentName, String toolId,
                               String toolName, JsonNode args, String actionHash, String title, String reason,
                               String intentText, String intentVerdict, String intentReason, String policyId,
                               Integer policyVersion, String tokenJti, String status, String requestedBy,
                               String requestedByName, String decidedBy, String decidedByName,
                               OffsetDateTime decidedAt, String decisionNote, JsonNode result,
                               OffsetDateTime createdAt, OffsetDateTime expiresAt) {
    }
}
