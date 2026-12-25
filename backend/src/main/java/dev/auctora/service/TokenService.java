package dev.auctora.service;

import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import dev.auctora.config.AppProperties;
import dev.auctora.config.TenantContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class TokenService {
    private final JdbcClient jdbc;
    private final JdbcClient bootstrap;
    private final JwtService jwtService;
    private final AuditService auditService;
    private final AppProperties properties;
    private final TransactionTemplate transactions;

    public TokenService(JdbcClient jdbc, @Qualifier("bootstrapJdbcClient") JdbcClient bootstrap,
                        JwtService jwtService, AuditService auditService, AppProperties properties,
                        PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.bootstrap = bootstrap;
        this.jwtService = jwtService;
        this.auditService = auditService;
        this.properties = properties;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Transactional
    public MintedToken mintForAgent(String workspaceId, String agentId, String userId, String intentId) {
        return mintForAgent(workspaceId, agentId, userId, intentId, null);
    }

    @Transactional
    public MintedToken mintForAgent(String workspaceId, String agentId, String userId, String intentId,
                                    String dpopJkt) {
        AgentAuthRow agent = jdbc.sql("""
                        SELECT id, workspace_id, name, status FROM agents
                        WHERE workspace_id = :ws AND id = :agent
                        """)
                .param("ws", workspaceId)
                .param("agent", agentId)
                .query((rs, rowNum) -> new AgentAuthRow(rs.getString("id"), rs.getString("workspace_id"),
                        rs.getString("name"), rs.getString("status")))
                .optional()
                .orElseThrow(() -> ApiException.unauthorized("agent_not_found", "Agent does not exist."));
        if (!"ACTIVE".equals(agent.status())) {
            throw ApiException.forbidden("agent_disabled", "Agent is disabled.");
        }
        String familyId = Ids.uuid();
        String jti = Ids.uuid();
        OffsetDateTime now = Ids.now();
        OffsetDateTime expiresAt = now.plusSeconds(properties.getTokenTtlSeconds());

        jdbc.sql("""
                        INSERT INTO token_families (id, workspace_id, root_user_id, root_agent_id, status, created_at)
                        VALUES (:id, :ws, :user, :agent, 'ACTIVE', :at)
                        """)
                .param("id", familyId)
                .param("ws", workspaceId)
                .param("user", userId)
                .param("agent", agentId)
                .param("at", now)
                .update();
        jdbc.sql("""
                        INSERT INTO issued_tokens (jti, family_id, workspace_id, agent_id, subject_user_id, intent_id,
                                                   parent_jti, depth, status, expires_at, created_at)
                        VALUES (:jti, :family, :ws, :agent, :user, :intent, NULL, 1, 'ACTIVE', :exp, :at)
                        """)
                .param("jti", jti)
                .param("family", familyId)
                .param("ws", workspaceId)
                .param("agent", agentId)
                .param("user", userId)
                .param("intent", intentId)
                .param("exp", expiresAt)
                .param("at", now)
                .update();

        String token = jwtService.issueAgentToken(agent.id(), agent.name(), workspaceId, userId, familyId,
                intentId, jti, expiresAt.toInstant(), dpopJkt);
        return new MintedToken(token, properties.getTokenTtlSeconds(), jti, familyId, agentId, intentId, expiresAt);
    }

    /** Mints a token for a signed-in human running a Playground session, binding their message as intent. */
    @Transactional
    public MintedToken mintForUserIntent(String workspaceId, String agentId, String userId, String intentText) {
        String intentId = Ids.uuid();
        String text = (intentText == null || intentText.isBlank())
                ? "No explicit intent was provided."
                : intentText.trim();
        if (text.length() > 4000) {
            text = text.substring(0, 4000);
        }
        jdbc.sql("""
                        INSERT INTO intents (id, workspace_id, user_id, agent_id, text, created_at)
                        VALUES (:id, :ws, :user, :agent, :text, :at)
                        """)
                .param("id", intentId)
                .param("ws", workspaceId)
                .param("user", userId)
                .param("agent", agentId)
                .param("text", text)
                .param("at", Ids.now())
                .update();
        MintedToken minted = mintForAgent(workspaceId, agentId, userId, intentId);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("agentId", agentId);
        payload.put("subjectUserId", userId);
        payload.put("jti", minted.jti());
        payload.put("familyId", minted.familyId());
        payload.put("intentId", intentId);
        payload.put("intent", text.length() > 240 ? text.substring(0, 240) + "…" : text);
        payload.put("expiresAt", minted.expiresAt().toString());
        payload.put("source", "playground");
        auditService.log(workspaceId, "token.issued", payload);
        return minted;
    }

    /**
     * External token exchange: client credentials + optional stated intent.
     */
    public TokenResponse exchange(String clientId, String clientSecret, String intentText) {
        return exchange(clientId, clientSecret, intentText, null);
    }

    public TokenResponse exchange(String clientId, String clientSecret, String intentText, String dpopJkt) {
        if (clientId == null || clientId.isBlank() || clientSecret == null || clientSecret.isBlank()) {
            throw ApiException.badRequest("invalid_request", "clientId and clientSecret are required.");
        }
        // Client credentials are not workspace-scoped, so the initial lookup needs the bootstrap client.
        AgentClientRow agent = bootstrap.sql("""
                        SELECT id, workspace_id, name, owner_user_id, status, secret_hash
                        FROM agents WHERE client_id = :cid
                        """)
                .param("cid", clientId.trim())
                .query((rs, rowNum) -> new AgentClientRow(rs.getString("id"), rs.getString("workspace_id"),
                        rs.getString("name"), rs.getString("owner_user_id"), rs.getString("status"),
                        rs.getString("secret_hash")))
                .optional()
                .orElseThrow(() -> ApiException.unauthorized("invalid_client", "Unknown agent client."));
        if (!CryptoService.constantTimeEquals(agent.secretHash(), CryptoService.sha256Hex(clientSecret))) {
            throw ApiException.unauthorized("invalid_client", "Invalid agent credentials.");
        }
        if (!"ACTIVE".equals(agent.status())) {
            throw ApiException.forbidden("agent_disabled", "Agent is disabled.");
        }
        String intentId = Ids.uuid();
        String text = (intentText == null || intentText.isBlank())
                ? "No explicit intent was provided by the calling agent."
                : intentText.trim();
        if (text.length() > 4000) {
            text = text.substring(0, 4000);
        }
        final String finalText = text;
        return TenantContext.runWith(agent.workspaceId(), () -> transactions.execute(status -> {
            jdbc.sql("INSERT INTO intents (id, workspace_id, user_id, agent_id, text, created_at) VALUES (:id, :ws, :user, :agent, :text, :at)")
                    .param("id", intentId)
                    .param("ws", agent.workspaceId())
                    .param("user", agent.ownerUserId())
                    .param("agent", agent.id())
                    .param("text", finalText)
                    .param("at", Ids.now())
                    .update();

            MintedToken minted = mintForAgent(agent.workspaceId(), agent.id(), agent.ownerUserId(), intentId, dpopJkt);

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("agentId", agent.id());
            payload.put("agentName", agent.name());
            payload.put("subjectUserId", agent.ownerUserId());
            payload.put("jti", minted.jti());
            payload.put("familyId", minted.familyId());
            payload.put("intentId", intentId);
            payload.put("intent", finalText.length() > 240 ? finalText.substring(0, 240) + "…" : finalText);
            payload.put("expiresAt", minted.expiresAt().toString());
            auditService.log(agent.workspaceId(), "token.issued", payload);

            return new TokenResponse(minted.accessToken(), "Bearer", minted.expiresIn(),
                    agent.id(), agent.workspaceId(), intentId);
        }));
    }

    @Transactional
    public void revokeAgentTokens(String workspaceId, String agentId) {
        OffsetDateTime now = Ids.now();
        jdbc.sql("""
                        UPDATE issued_tokens SET status = 'REVOKED', revoked_at = :now
                        WHERE workspace_id = :ws AND agent_id = :agent AND status = 'ACTIVE'
                        """)
                .param("now", now)
                .param("ws", workspaceId)
                .param("agent", agentId)
                .update();
        jdbc.sql("""
                        UPDATE token_families SET status = 'REVOKED', revoked_at = :now
                        WHERE workspace_id = :ws AND root_agent_id = :agent AND status = 'ACTIVE'
                        """)
                .param("now", now)
                .param("ws", workspaceId)
                .param("agent", agentId)
                .update();
    }

    public TokenRecord findToken(String jti) {
        return jdbc.sql("""
                        SELECT t.jti, t.family_id, t.workspace_id, t.agent_id, t.subject_user_id, t.intent_id,
                               t.status, t.expires_at, f.status AS family_status
                        FROM issued_tokens t JOIN token_families f ON f.id = t.family_id
                        WHERE t.jti = :jti
                        """)
                .param("jti", jti)
                .query((rs, rowNum) -> new TokenRecord(
                        rs.getString("jti"),
                        rs.getString("family_id"),
                        rs.getString("workspace_id"),
                        rs.getString("agent_id"),
                        rs.getString("subject_user_id"),
                        rs.getString("intent_id"),
                        rs.getString("status"),
                        rs.getObject("expires_at", OffsetDateTime.class),
                        rs.getString("family_status")))
                .optional()
                .orElseThrow(() -> ApiException.unauthorized("invalid_token", "Token is not recognized."));
    }

    private record AgentAuthRow(String id, String workspaceId, String name, String status) {
    }

    private record AgentClientRow(String id, String workspaceId, String name, String ownerUserId, String status,
                                  String secretHash) {
    }

    public record MintedToken(String accessToken, long expiresIn, String jti, String familyId, String agentId,
                              String intentId, OffsetDateTime expiresAt) {
    }

    public record TokenRecord(String jti, String familyId, String workspaceId, String agentId, String subjectUserId,
                              String intentId, String status, OffsetDateTime expiresAt, String familyStatus) {
    }

    public record TokenResponse(String accessToken, String tokenType, long expiresIn, String agentId,
                                String workspaceId, String intentId) {
    }
}
