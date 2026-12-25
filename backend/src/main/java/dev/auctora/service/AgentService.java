package dev.auctora.service;

import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AgentService {
    private final JdbcClient jdbc;
    private final AuditService audit;
    private final TokenService tokenService;

    public AgentService(JdbcClient jdbc, AuditService audit, TokenService tokenService) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.tokenService = tokenService;
    }

    public List<AgentView> list(String workspaceId) {
        return jdbc.sql("""
                        SELECT id, workspace_id, name, description, owner_user_id, status, client_id, secret_prefix,
                               created_at, updated_at
                        FROM agents WHERE workspace_id = :ws ORDER BY created_at ASC
                        """)
                .param("ws", workspaceId)
                .query((rs, rowNum) -> mapView(rs))
                .list();
    }

    public AgentView get(String workspaceId, String agentId) {
        return jdbc.sql("""
                        SELECT id, workspace_id, name, description, owner_user_id, status, client_id, secret_prefix,
                               created_at, updated_at
                        FROM agents WHERE workspace_id = :ws AND id = :id
                        """)
                .param("ws", workspaceId)
                .param("id", agentId)
                .query((rs, rowNum) -> mapView(rs))
                .optional()
                .orElseThrow(() -> ApiException.notFound("agent_not_found", "Agent not found."));
    }

    @Transactional
    public AgentCreated create(String workspaceId, String userId, String name, String description) {
        if (name == null || name.isBlank() || name.length() > 100) {
            throw ApiException.badRequest("invalid_agent", "Agent name must be 1–100 characters.");
        }
        String agentId = Ids.uuid();
        String clientId = "agt_" + Ids.uuid().replace("-", "").substring(0, 18);
        String secret = CryptoService.randomSecret("auc_sk_", 24);
        OffsetDateTime now = Ids.now();
        jdbc.sql("""
                        INSERT INTO agents (id, workspace_id, name, description, owner_user_id, status,
                                            client_id, secret_hash, secret_prefix, created_at, updated_at)
                        VALUES (:id, :ws, :name, :desc, :owner, 'ACTIVE', :clientId, :secretHash, :prefix, :at, :at)
                        """)
                .param("id", agentId)
                .param("ws", workspaceId)
                .param("name", name.trim())
                .param("desc", description == null ? "" : description.trim())
                .param("owner", userId)
                .param("clientId", clientId)
                .param("secretHash", CryptoService.sha256Hex(secret))
                .param("prefix", secret.substring(0, 12))
                .param("at", now)
                .update();
        // Bind to the currently active workspace policy.
        jdbc.sql("SELECT id FROM policies WHERE workspace_id = :ws AND active = TRUE ORDER BY version DESC LIMIT 1")
                .param("ws", workspaceId)
                .query(String.class)
                .optional()
                .ifPresent(policyId -> jdbc.sql("INSERT INTO agent_policies (agent_id, workspace_id, policy_id) VALUES (:agent, :ws, :policy)")
                        .param("agent", agentId)
                        .param("ws", workspaceId)
                        .param("policy", policyId)
                        .update());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("agentId", agentId);
        payload.put("name", name.trim());
        payload.put("ownerUserId", userId);
        audit.log(workspaceId, "agent.created", payload);
        return new AgentCreated(get(workspaceId, agentId), secret);
    }

    @Transactional
    public AgentCreated rotateSecret(String workspaceId, String agentId) {
        get(workspaceId, agentId);
        OffsetDateTime now = Ids.now();
        String secret = CryptoService.randomSecret("auc_sk_", 24);
        jdbc.sql("UPDATE agents SET secret_hash = :hash, secret_prefix = :prefix, updated_at = :at WHERE workspace_id = :ws AND id = :id")
                .param("hash", CryptoService.sha256Hex(secret))
                .param("prefix", secret.substring(0, 12))
                .param("at", now)
                .param("ws", workspaceId)
                .param("id", agentId)
                .update();
        // Rotating the credential is a containment action: every token minted from the old secret
        // is revoked, and pending approvals bound to them can no longer execute.
        tokenService.revokeAgentTokens(workspaceId, agentId);
        int cancelled = jdbc.sql("""
                        UPDATE approval_requests
                        SET status = 'CANCELLED', decided_at = :now, decision_note = 'Cancelled because the agent''s secret was rotated.'
                        WHERE workspace_id = :ws AND agent_id = :agent AND status = 'PENDING'
                        """)
                .param("now", now)
                .param("ws", workspaceId)
                .param("agent", agentId)
                .update();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("agentId", agentId);
        payload.put("cancelledApprovals", cancelled);
        audit.log(workspaceId, "agent.secret_rotated", payload);
        return new AgentCreated(get(workspaceId, agentId), secret);
    }

    @Transactional
    public AgentView disable(String workspaceId, String agentId) {
        get(workspaceId, agentId);
        OffsetDateTime now = Ids.now();
        jdbc.sql("UPDATE agents SET status = 'DISABLED', updated_at = :at WHERE workspace_id = :ws AND id = :id")
                .param("at", now)
                .param("ws", workspaceId)
                .param("id", agentId)
                .update();
        tokenService.revokeAgentTokens(workspaceId, agentId);
        int cancelled = jdbc.sql("""
                        UPDATE approval_requests
                        SET status = 'CANCELLED', decided_at = :now, decision_note = 'Cancelled because the agent was disabled.'
                        WHERE workspace_id = :ws AND agent_id = :agent AND status = 'PENDING'
                        """)
                .param("now", now)
                .param("ws", workspaceId)
                .param("agent", agentId)
                .update();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("agentId", agentId);
        payload.put("cancelledApprovals", cancelled);
        audit.log(workspaceId, "agent.disabled", payload);
        return get(workspaceId, agentId);
    }

    @Transactional
    public AgentView enable(String workspaceId, String agentId) {
        get(workspaceId, agentId);
        jdbc.sql("UPDATE agents SET status = 'ACTIVE', updated_at = :at WHERE workspace_id = :ws AND id = :id")
                .param("at", Ids.now())
                .param("ws", workspaceId)
                .param("id", agentId)
                .update();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("agentId", agentId);
        audit.log(workspaceId, "agent.enabled", payload);
        return get(workspaceId, agentId);
    }

    private AgentView mapView(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new AgentView(
                rs.getString("id"),
                rs.getString("workspace_id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getString("owner_user_id"),
                rs.getString("status"),
                rs.getString("client_id"),
                rs.getString("secret_prefix"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    public record AgentView(String id, String workspaceId, String name, String description, String ownerUserId,
                            String status, String clientId, String secretPrefix, OffsetDateTime createdAt,
                            OffsetDateTime updatedAt) {
    }

    public record AgentCreated(AgentView agent, String clientSecret) {
    }
}
