package dev.auctora.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Resolves OWNER-configured OAuth providers from the database (no bundled presets). */
@Service
public class OAuthConnectorRegistry {
    private final OAuthProviderConfigService configService;
    private final ObjectMapper mapper;

    public OAuthConnectorRegistry(OAuthProviderConfigService configService, ObjectMapper mapper) {
        this.configService = configService;
        this.mapper = mapper;
    }

    public OAuthConnector require(String provider) {
        String key = normalize(provider);
        var row = configService.find(key)
                .orElseThrow(() -> ApiException.badRequest("oauth_not_configured",
                        "OAuth provider '" + key + "' is not configured. An OWNER can add it in Settings."));
        OAuthProperties.Provider cfg = new OAuthProperties.Provider();
        cfg.setClientId(row.clientId());
        cfg.setClientSecret(row.clientSecret());
        cfg.setScopes(row.scopes());
        cfg.setAuthorizeUrl(row.authorizeUrl());
        cfg.setTokenUrl(row.tokenUrl());
        cfg.setUserInfoUrl(row.userInfoUrl());
        cfg.setRevokeUrl(row.revokeUrl());
        cfg.setApiBaseUrl(row.apiBaseUrl());
        return new HttpOAuthConnector(key, cfg, mapper);
    }

    public Map<String, OAuthConnector> all() {
        Map<String, OAuthConnector> out = new LinkedHashMap<>();
        for (var row : configService.all()) {
            out.put(row.name(), require(row.name()));
        }
        return out;
    }

    public static String normalize(String provider) {
        if (provider == null || provider.isBlank() || !provider.matches("[a-zA-Z0-9_-]{2,40}")) {
            throw ApiException.badRequest("invalid_oauth_provider", "Invalid OAuth provider name.");
        }
        return provider.toLowerCase(Locale.ROOT);
    }
}
