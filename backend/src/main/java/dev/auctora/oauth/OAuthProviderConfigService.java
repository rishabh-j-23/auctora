package dev.auctora.oauth;

import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import dev.auctora.service.CryptoService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** OWNER-managed OAuth provider registry; client secrets are encrypted with the master key. */
@Service
public class OAuthProviderConfigService {
    private final JdbcClient jdbc;
    private final CryptoService crypto;

    public OAuthProviderConfigService(JdbcClient jdbc, CryptoService crypto) {
        this.jdbc = jdbc;
        this.crypto = crypto;
    }

    public List<Map<String, Object>> list() {
        return jdbc.sql("""
                        SELECT name, client_id, scopes, authorize_url, token_url, user_info_url,
                               revoke_url, api_base_url, enabled, updated_at
                        FROM oauth_providers ORDER BY name ASC
                        """)
                .query((rs, rowNum) -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("name", rs.getString("name"));
                    out.put("clientId", rs.getString("client_id"));
                    out.put("scopes", rs.getString("scopes"));
                    out.put("authorizeUrl", rs.getString("authorize_url"));
                    out.put("tokenUrl", rs.getString("token_url"));
                    out.put("userInfoUrl", rs.getString("user_info_url"));
                    out.put("revokeUrl", rs.getString("revoke_url"));
                    out.put("apiBaseUrl", rs.getString("api_base_url"));
                    out.put("enabled", rs.getBoolean("enabled"));
                    out.put("updatedAt", rs.getObject("updated_at", OffsetDateTime.class));
                    return out;
                }).list();
    }

    public Optional<ProviderRow> find(String name) {
        return jdbc.sql("""
                        SELECT name, client_id, secret_ciphertext, scopes, authorize_url, token_url,
                               user_info_url, revoke_url, api_base_url, enabled
                        FROM oauth_providers WHERE name = :name AND enabled = TRUE
                        """)
                .param("name", name)
                .query((rs, rowNum) -> new ProviderRow(
                        rs.getString("name"),
                        rs.getString("client_id"),
                        crypto.decrypt("oauth-provider:" + name, rs.getString("secret_ciphertext")),
                        rs.getString("scopes"),
                        rs.getString("authorize_url"),
                        rs.getString("token_url"),
                        rs.getString("user_info_url"),
                        rs.getString("revoke_url"),
                        rs.getString("api_base_url")))
                .optional();
    }

    public List<ProviderRow> all() {
        List<ProviderRow> rows = new ArrayList<>();
        for (Map<String, Object> summary : list()) {
            find(String.valueOf(summary.get("name"))).ifPresent(rows::add);
        }
        return rows;
    }

    public Map<String, Object> upsert(String rawName, ProviderInput input) {
        String name = OAuthConnectorRegistry.normalize(rawName);
        if (input == null || input.clientId() == null || input.clientId().isBlank()
                || input.authorizeUrl() == null || input.tokenUrl() == null) {
            throw ApiException.badRequest("invalid_oauth_provider",
                    "clientId, authorizeUrl and tokenUrl are required.");
        }
        validateUrl(input.authorizeUrl(), "authorizeUrl");
        validateUrl(input.tokenUrl(), "tokenUrl");
        validateUrl(input.userInfoUrl(), "userInfoUrl");
        validateUrl(input.revokeUrl(), "revokeUrl");
        validateUrl(input.apiBaseUrl(), "apiBaseUrl");

        String existingCipher = jdbc.sql("SELECT secret_ciphertext FROM oauth_providers WHERE name = :name")
                .param("name", name).query(String.class).optional().orElse(null);
        String secret = input.clientSecret();
        if ((secret == null || secret.isBlank()) && existingCipher == null) {
            throw ApiException.badRequest("invalid_oauth_provider", "clientSecret is required.");
        }
        String cipher = secret == null || secret.isBlank()
                ? existingCipher
                : crypto.encrypt("oauth-provider:" + name, secret);
        OffsetDateTime now = Ids.now();
        jdbc.sql("DELETE FROM oauth_providers WHERE name = :name").param("name", name).update();
        jdbc.sql("""
                        INSERT INTO oauth_providers (name, client_id, secret_ciphertext, scopes,
                                                     authorize_url, token_url, user_info_url, revoke_url,
                                                     api_base_url, enabled, created_at, updated_at)
                        VALUES (:name, :clientId, :cipher, :scopes, :authorize, :token, :userInfo,
                                :revoke, :apiBase, :enabled, :at, :at)
                        """)
                .param("name", name)
                .param("clientId", input.clientId().trim())
                .param("cipher", cipher)
                .param("scopes", input.scopes() == null ? "" : input.scopes().trim())
                .param("authorize", input.authorizeUrl().trim())
                .param("token", input.tokenUrl().trim())
                .param("userInfo", input.userInfoUrl() == null ? "" : input.userInfoUrl().trim())
                .param("revoke", input.revokeUrl() == null ? "" : input.revokeUrl().trim())
                .param("apiBase", input.apiBaseUrl() == null ? "" : input.apiBaseUrl().trim())
                .param("enabled", input.enabled() == null || input.enabled())
                .param("at", now)
                .update();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name);
        out.put("clientId", input.clientId().trim());
        out.put("scopes", input.scopes() == null ? "" : input.scopes().trim());
        out.put("authorizeUrl", input.authorizeUrl().trim());
        out.put("tokenUrl", input.tokenUrl().trim());
        out.put("enabled", input.enabled() == null || input.enabled());
        return out;
    }

    public void delete(String rawName) {
        String name = OAuthConnectorRegistry.normalize(rawName);
        jdbc.sql("DELETE FROM oauth_providers WHERE name = :name").param("name", name).update();
    }

    private static void validateUrl(String url, String field) {
        if (url == null || url.isBlank()) return;
        if (!url.startsWith("https://") && !url.startsWith("http://localhost:")
                && !url.startsWith("http://127.0.0.1:")) {
            throw ApiException.badRequest("invalid_oauth_provider",
                    field + " must use HTTPS (loopback HTTP allowed for local testing).");
        }
    }

    public record ProviderRow(String name, String clientId, String clientSecret, String scopes,
                              String authorizeUrl, String tokenUrl, String userInfoUrl,
                              String revokeUrl, String apiBaseUrl) {
    }

    public record ProviderInput(String clientId, String clientSecret, String scopes,
                                String authorizeUrl, String tokenUrl, String userInfoUrl,
                                String revokeUrl, String apiBaseUrl, Boolean enabled) {
    }
}
