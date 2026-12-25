package dev.auctora.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Resolves configured OAuth providers by name; all connector URLs/credentials are BYO config. */
@Service
public class OAuthConnectorRegistry {
    private final OAuthProperties properties;
    private final ObjectMapper mapper;
    private final Map<String, OAuthConnector> connectors = new ConcurrentHashMap<>();

    public OAuthConnectorRegistry(OAuthProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        properties.getProviders().forEach((name, config) -> {
            if (isConfigured(config)) {
                connectors.put(normalize(name), new HttpOAuthConnector(normalize(name), config, mapper));
            }
        });
    }

    public OAuthConnector require(String provider) {
        String key = normalize(provider);
        OAuthConnector connector = connectors.get(key);
        if (connector == null) {
            throw ApiException.badRequest("oauth_not_configured",
                    "OAuth provider '" + key + "' is not configured (set AUCTORA_OAUTH_"
                            + key.toUpperCase(Locale.ROOT) + "_CLIENT_ID / _CLIENT_SECRET).");
        }
        return connector;
    }

    public Map<String, OAuthConnector> all() {
        return connectors;
    }

    public static String normalize(String provider) {
        if (provider == null || provider.isBlank() || !provider.matches("[a-zA-Z0-9_-]{2,40}")) {
            throw ApiException.badRequest("invalid_oauth_provider", "Invalid OAuth provider name.");
        }
        return provider.toLowerCase(Locale.ROOT);
    }

    private static boolean isConfigured(OAuthProperties.Provider config) {
        return config != null
                && !config.getClientId().isBlank()
                && !config.getClientSecret().isBlank()
                && !config.getAuthorizeUrl().isBlank()
                && !config.getTokenUrl().isBlank();
    }
}
