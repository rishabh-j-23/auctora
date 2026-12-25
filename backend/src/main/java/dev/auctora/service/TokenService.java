package dev.auctora.service;

import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import dev.auctora.config.AppProperties;
import dev.auctora.config.InstanceSettingsService;
import dev.auctora.config.TenantContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class TokenService {
    private final JdbcClient jdbc;
    private final JdbcClient bootstrap;
    private final JwtService jwtService;
    private final AuditService auditService;
    private final AppProperties properties;
    private final InstanceSettingsService settings;
    private final TransactionTemplate transactions;

    public TokenService(JdbcClient jdbc, @Qualifier("bootstrapJdbcClient") JdbcClient bootstrap,
                        JwtService jwtService, AuditService auditService, AppProperties properties,
                        InstanceSettingsService settings, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.bootstrap = bootstrap;
        this.jwtService = jwtService;
        this.auditService = auditService;
        this.properties = properties;
        this.settings = settings;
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
        OffsetDateTime expiresAt = now.plusSeconds(settings.get().tokenTtlSeconds());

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
        return new MintedToken(token, settings.get().tokenTtlSeconds(), jti, familyId, agentId, intentId, expiresAt);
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

    /**
     * Mints a scoped child token for another agent in the same workspace, inheriting the parent's
     * token family and subject user while recording parent_jti and depth for cascade revocation.
     */
    @Transactional
    public DelegatedToken delegate(String workspaceId, TokenRecord parent, String childAgentId,
                                   String intentText, String dpopJkt) {
        OffsetDateTime now = Ids.now();
        if (!"ACTIVE".equals(parent.status()) || !"ACTIVE".equals(parent.familyStatus())) {
            throw ApiException.unauthorized("token_revoked", "This token or its token family has been revoked.");
        }
        if (parent.expiresAt().isBefore(now)) {
            throw ApiException.unauthorized("token_expired", "Token has expired.");
        }
        if (childAgentId == null || childAgentId.isBlank() || childAgentId.equals(parent.agentId())) {
            throw ApiException.badRequest("invalid_delegation", "A distinct child agent is required.");
        }
        if (parent.depth() >= settings.get().delegationMaxDepth()) {
            throw ApiException.forbidden("delegation_depth_exceeded",
                    "Delegation depth is limited to " + settings.get().delegationMaxDepth() + " levels.");
        }
        AgentAuthRow child = jdbc.sql("""
                        SELECT id, workspace_id, name, status FROM agents
                        WHERE workspace_id = :ws AND id = :agent
                        """)
                .param("ws", workspaceId)
                .param("agent", childAgentId)
                .query((rs, rowNum) -> new AgentAuthRow(rs.getString("id"), rs.getString("workspace_id"),
                        rs.getString("name"), rs.getString("status")))
                .optional()
                .orElseThrow(() -> ApiException.notFound("agent_not_found", "Child agent does not exist."));
        if (!"ACTIVE".equals(child.status())) {
            throw ApiException.forbidden("agent_disabled", "Child agent is disabled.");
        }

        String intentId = Ids.uuid();
        String text = (intentText == null || intentText.isBlank())
                ? "No explicit intent was provided by the delegating agent."
                : intentText.trim();
        if (text.length() > 4000) text = text.substring(0, 4000);
        jdbc.sql("INSERT INTO intents (id, workspace_id, user_id, agent_id, text, created_at) "
                        + "VALUES (:id, :ws, :user, :agent, :text, :at)")
                .param("id", intentId)
                .param("ws", workspaceId)
                .param("user", parent.subjectUserId())
                .param("agent", child.id())
                .param("text", text)
                .param("at", now)
                .update();

        // A delegated token can never outlive its parent.
        OffsetDateTime expiresAt = parent.expiresAt().isBefore(now.plusSeconds(settings.get().tokenTtlSeconds()))
                ? parent.expiresAt()
                : now.plusSeconds(settings.get().tokenTtlSeconds());
        String jti = Ids.uuid();
        int depth = parent.depth() + 1;
        jdbc.sql("""
                        INSERT INTO issued_tokens (jti, family_id, workspace_id, agent_id, subject_user_id, intent_id,
                                                   parent_jti, depth, status, expires_at, created_at)
                        VALUES (:jti, :family, :ws, :agent, :user, :intent, :parent, :depth, 'ACTIVE', :exp, :at)
                        """)
                .param("jti", jti)
                .param("family", parent.familyId())
                .param("ws", workspaceId)
                .param("agent", child.id())
                .param("user", parent.subjectUserId())
                .param("intent", intentId)
                .param("parent", parent.jti())
                .param("depth", depth)
                .param("exp", expiresAt)
                .param("at", now)
                .update();

        String token = jwtService.issueAgentToken(child.id(), child.name(), workspaceId, parent.subjectUserId(),
                parent.familyId(), intentId, jti, expiresAt.toInstant(), dpopJkt);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("parentJti", parent.jti());
        payload.put("parentAgentId", parent.agentId());
        payload.put("childJti", jti);
        payload.put("childAgentId", child.id());
        payload.put("depth", depth);
        payload.put("familyId", parent.familyId());
        payload.put("intent", text.length() > 240 ? text.substring(0, 240) + "…" : text);
        auditService.log(workspaceId, "token.delegated", payload);
        return new DelegatedToken(token, "Bearer", java.time.Duration.between(now, expiresAt).getSeconds(),
                child.id(), workspaceId, intentId, parent.familyId(), jti, parent.jti(), depth, expiresAt);
    }

    /** Checks that every ancestor in a delegation chain is active, unexpired and in the same family. */
    public void verifyDelegationChain(TokenRecord record, OffsetDateTime now) {
        String parentJti = record.parentJti();
        int hops = 0;
        while (parentJti != null) {
            if (++hops > settings.get().delegationMaxDepth()) {
                throw ApiException.unauthorized("invalid_token", "Delegation chain exceeds maximum depth.");
            }
            ParentRow parent = jdbc.sql("""
                            SELECT jti, parent_jti, family_id, workspace_id, status, expires_at
                            FROM issued_tokens WHERE jti = :jti AND workspace_id = :ws
                            """)
                    .param("jti", parentJti)
                    .param("ws", record.workspaceId())
                    .query((rs, rowNum) -> new ParentRow(rs.getString("jti"), rs.getString("parent_jti"),
                            rs.getString("family_id"), rs.getString("workspace_id"), rs.getString("status"),
                            rs.getObject("expires_at", OffsetDateTime.class)))
                    .optional()
                    .orElseThrow(() -> ApiException.unauthorized("token_revoked",
                            "An ancestor token in this delegation chain is missing."));
            if (!"ACTIVE".equals(parent.status())
                    || !parent.familyId().equals(record.familyId())
                    || !parent.workspaceId().equals(record.workspaceId())) {
                throw ApiException.unauthorized("token_revoked", "An ancestor token has been revoked.");
            }
            if (parent.expiresAt().isBefore(now)) {
                throw ApiException.unauthorized("token_expired", "An ancestor token has expired.");
            }
            parentJti = parent.parentJti();
        }
    }

    /** Revokes a token and every descendant in its delegation subtree; returns the number of tokens revoked. */
    @Transactional
    public int revokeTree(String rootJti, String workspaceId, OffsetDateTime now) {
        Deque<String> queue = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        List<String> all = new ArrayList<>();
        queue.add(rootJti);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            if (!seen.add(current)) continue;
            all.add(current);
            jdbc.sql("SELECT jti FROM issued_tokens WHERE parent_jti = :parent AND workspace_id = :ws")
                    .param("parent", current)
                    .param("ws", workspaceId)
                    .query(String.class)
                    .list()
                    .forEach(queue::add);
        }
        return jdbc.sql("""
                        UPDATE issued_tokens SET status = 'REVOKED', revoked_at = :now
                        WHERE workspace_id = :ws AND jti IN (:jtis) AND status = 'ACTIVE'
                        """)
                .param("now", now)
                .param("ws", workspaceId)
                .param("jtis", all)
                .update();
    }

    @Transactional
    public void revokeAgentTokens(String workspaceId, String agentId) {
        OffsetDateTime now = Ids.now();
        List<String> agentJtis = jdbc.sql(
                        "SELECT jti FROM issued_tokens WHERE workspace_id = :ws AND agent_id = :agent")
                .param("ws", workspaceId)
                .param("agent", agentId)
                .query(String.class)
                .list();
        for (String jti : agentJtis) {
            revokeTree(jti, workspaceId, now);
        }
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
                               t.status, t.expires_at, f.status AS family_status, t.parent_jti, t.depth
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
                        rs.getString("family_status"),
                        rs.getString("parent_jti"),
                        rs.getInt("depth")))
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

    private record ParentRow(String jti, String parentJti, String familyId, String workspaceId, String status,
                             OffsetDateTime expiresAt) {
    }

    public record TokenRecord(String jti, String familyId, String workspaceId, String agentId, String subjectUserId,
                              String intentId, String status, OffsetDateTime expiresAt, String familyStatus,
                              String parentJti, int depth) {
    }

    public record DelegatedToken(String accessToken, String tokenType, long expiresIn, String agentId,
                                 String workspaceId, String intentId, String familyId, String jti,
                                 String parentJti, int depth, OffsetDateTime expiresAt) {
    }

    public record TokenResponse(String accessToken, String tokenType, long expiresIn, String agentId,
                                String workspaceId, String intentId) {
    }
}
