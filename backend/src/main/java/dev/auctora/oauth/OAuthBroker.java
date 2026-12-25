package dev.auctora.oauth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import dev.auctora.config.InstanceSettingsService;
import dev.auctora.config.TenantContext;
import dev.auctora.service.AuditService;
import dev.auctora.service.CredentialService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Manages OAuth connection state, encrypted token storage and proactive refresh before tool execution.
 * Plaintext access/refresh tokens exist only in memory and inside AES-256-GCM ciphertext; audit events
 * and credential hints never contain token material.
 */
@Service
public class OAuthBroker {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long REFRESH_SKEW_SECONDS = 60;

    private final OAuthConnectorRegistry registry;
    private final InstanceSettingsService settings;
    private final CredentialService credentials;
    private final AuditService audit;
    private final JdbcClient jdbc;
    private final JdbcClient bootstrap;
    private final ObjectMapper mapper;

    public OAuthBroker(OAuthConnectorRegistry registry, InstanceSettingsService settings,
                       CredentialService credentials, AuditService audit, JdbcClient jdbc,
                       @Qualifier("bootstrapJdbcClient") JdbcClient bootstrap, ObjectMapper mapper) {
        this.registry = registry;
        this.settings = settings;
        this.credentials = credentials;
        this.audit = audit;
        this.jdbc = jdbc;
        this.bootstrap = bootstrap;
        this.mapper = mapper;
    }

    public StartResult start(String workspaceId, String userId, String provider, String requestBaseUrl) {
        OAuthConnector connector = registry.require(provider);
        String state = randomBase64(32);
        String verifier = randomBase64(48);
        String challenge = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(dev.auctora.service.CryptoService.sha256(verifier.getBytes(StandardCharsets.US_ASCII)));
        InstanceSettingsService.Config config = settings.get();
        String redirectUri = config.oauthRedirectUri().isBlank()
                ? requestBaseUrl.replaceAll("/+$", "") + "/api/oauth/callback"
                : config.oauthRedirectUri();
        OffsetDateTime now = Ids.now();
        OffsetDateTime expiresAt = now.plusSeconds(config.oauthStateTtlSeconds());
        jdbc.sql("""
                        INSERT INTO oauth_pending_connections
                            (workspace_id, user_id, provider, state, code_verifier, redirect_uri, created_at, expires_at)
                        VALUES (:ws, :user, :provider, :state, :verifier, :redirect, :at, :exp)
                        """)
                .param("ws", workspaceId)
                .param("user", userId)
                .param("provider", connector.provider())
                .param("state", state)
                .param("verifier", verifier)
                .param("redirect", redirectUri)
                .param("at", now)
                .param("exp", expiresAt)
                .update();
        return new StartResult(connector.provider(), state,
                connector.authorizationUrl(state, challenge, redirectUri), expiresAt);
    }

    @Transactional("bootstrapTransactionManager")
    public CallbackResult callback(String code, String state) {
        if (code == null || code.isBlank() || state == null || state.isBlank()) {
            throw ApiException.badRequest("oauth_invalid_state", "Missing OAuth code or state.");
        }
        PendingRow pending = bootstrap.sql("""
                        SELECT workspace_id, user_id, provider, code_verifier, redirect_uri, expires_at
                        FROM oauth_pending_connections WHERE state = :state
                        """)
                .param("state", state)
                .query((rs, rowNum) -> new PendingRow(
                        rs.getString("workspace_id"),
                        rs.getString("user_id"),
                        rs.getString("provider"),
                        rs.getString("code_verifier"),
                        rs.getString("redirect_uri"),
                        rs.getObject("expires_at", OffsetDateTime.class)))
                .optional()
                .orElseThrow(() -> ApiException.badRequest("oauth_invalid_state", "Unknown or expired OAuth state."));
        bootstrap.sql("DELETE FROM oauth_pending_connections WHERE state = :state")
                .param("state", state).update();
        if (pending.expiresAt().isBefore(Ids.now())) {
            throw ApiException.badRequest("oauth_invalid_state", "OAuth state has expired.");
        }

        OAuthConnector connector = registry.require(pending.provider());
        OAuthConnector.OAuthTokens tokens = connector.exchangeCode(code, pending.codeVerifier(), pending.redirectUri());
        String label = connector.accountLabel(tokens.accessToken());
        String payload = serialize(connector.provider(), tokens, Ids.now().plusSeconds(tokens.expiresInSeconds()));

        return TenantContext.runWith(pending.workspaceId(), () -> {
            // Create with a non-secret placeholder, then rotate in the credential's derived key.
            var created = credentials.create(pending.workspaceId(), "OAuth " + label, "OAUTH2", "pending");
            String hint = "•••• " + connector.provider();
            String cipher = credentials.encrypt(pending.workspaceId(), created.id(), payload);
            credentials.updateCiphertext(pending.workspaceId(), created.id(), cipher, hint);
            Map<String, Object> auditPayload = new LinkedHashMap<>();
            auditPayload.put("provider", connector.provider());
            auditPayload.put("credentialId", created.id());
            auditPayload.put("scope", tokens.scope());
            audit.log(pending.workspaceId(), "oauth.connected", auditPayload);
            return new CallbackResult(connector.provider(), created.id(), label);
        });
    }

    /** Resolves a credential for tool execution, refreshing OAuth access tokens when near expiry. */
    public String resolveForTool(String workspaceId, String credentialId) {
        String raw = credentials.resolve(workspaceId, credentialId);
        if (raw == null || !raw.startsWith("{")) {
            return raw;
        }
        try {
            JsonNode node = mapper.readTree(raw);
            if (!node.hasNonNull("refreshToken") || !node.hasNonNull("provider") || !node.hasNonNull("expiresAt")) {
                return raw;
            }
            OffsetDateTime expiresAt = OffsetDateTime.parse(node.get("expiresAt").asText());
            String accessToken = node.get("accessToken").asText();
            if (expiresAt.isAfter(Ids.now().plusSeconds(REFRESH_SKEW_SECONDS))) {
                return accessToken;
            }
            OAuthConnector connector = registry.require(node.get("provider").asText());
            OAuthConnector.OAuthTokens refreshed = connector.refresh(node.get("refreshToken").asText());
            String newRefresh = refreshed.refreshToken() == null
                    ? node.get("refreshToken").asText()
                    : refreshed.refreshToken();
            String updated = serialize(connector.provider(),
                    new OAuthConnector.OAuthTokens(refreshed.accessToken(), newRefresh,
                            refreshed.expiresInSeconds(), refreshed.scope()),
                    Ids.now().plusSeconds(refreshed.expiresInSeconds()));
            credentials.updateCiphertext(workspaceId, credentialId,
                    credentials.encrypt(workspaceId, credentialId, updated), "•••• " + connector.provider());
            audit.log(workspaceId, "oauth.token_refreshed",
                    Map.of("provider", connector.provider(), "credentialId", credentialId));
            return refreshed.accessToken();
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            // Not an OAuth token payload; treat as an opaque credential value.
            return raw;
        }
    }

    /** Best-effort provider-side revocation before deleting an OAuth credential. */
    public void revokeAndDelete(String workspaceId, String providerName) {
        String provider = OAuthConnectorRegistry.normalize(providerName);
        var matching = credentials.list(workspaceId).stream()
                .filter(c -> c.name().toLowerCase(Locale.ROOT).startsWith("oauth " + provider)
                        || c.hint().toLowerCase(Locale.ROOT).contains(provider))
                .toList();
        if (matching.isEmpty()) {
            throw ApiException.notFound("credential_not_found", "No connected " + provider + " credential.");
        }
        for (var credential : matching) {
            String raw = credentials.resolve(workspaceId, credential.id());
            try {
                JsonNode node = mapper.readTree(raw);
                OAuthConnector connector = registry.require(node.path("provider").asText(provider));
                connector.revoke(node.path("accessToken").asText(null), node.path("refreshToken").asText(null));
            } catch (Exception ignored) {
                // Still remove the local credential even if remote revocation is unavailable.
            }
            credentials.delete(workspaceId, credential.id());
        }
    }

    private String serialize(String provider, OAuthConnector.OAuthTokens tokens, OffsetDateTime expiresAt) {
        try {
            return mapper.writeValueAsString(Map.of(
                    "provider", provider,
                    "accessToken", tokens.accessToken(),
                    "refreshToken", tokens.refreshToken() == null ? "" : tokens.refreshToken(),
                    "expiresAt", expiresAt.toString(),
                    "scope", tokens.scope() == null ? "" : tokens.scope()));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String randomBase64(int bytes) {
        byte[] value = new byte[bytes];
        RANDOM.nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private record PendingRow(String workspaceId, String userId, String provider, String codeVerifier,
                              String redirectUri, OffsetDateTime expiresAt) {
    }

    public record StartResult(String provider, String state, String authorizationUrl, OffsetDateTime expiresAt) {
    }

    public record CallbackResult(String provider, String credentialId, String label) {
    }
}
