package dev.auctora.oauth;

import dev.auctora.service.OidcSettingsService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.stereotype.Component;

import java.util.Arrays;

/** Dynamic OIDC client registration driven by OWNER settings; no restart or env change required. */
@Component
public class OidcClientRegistrationRepository implements ClientRegistrationRepository {
    private final OidcSettingsService settings;
    private volatile ClientRegistration cached;
    private volatile String cacheKey;

    public OidcClientRegistrationRepository(OidcSettingsService settings) {
        this.settings = settings;
    }

    @Override
    public ClientRegistration findByRegistrationId(String registrationId) {
        if (!"oidc".equals(registrationId)) return null;
        OidcSettingsService.Internal config = settings.get();
        if (!config.settings().enabled() || config.settings().issuerUri().isBlank()
                || config.settings().clientId().isBlank() || config.clientSecret().isBlank()) {
            cached = null;
            cacheKey = null;
            return null;
        }
        String key = config.settings().issuerUri() + "|" + config.settings().clientId()
                + "|" + config.clientSecret() + "|" + config.settings().scopes();
        ClientRegistration existing = cached;
        if (existing != null && key.equals(cacheKey)) return existing;
        ClientRegistration built = ClientRegistrations
                .fromIssuerLocation(config.settings().issuerUri())
                .registrationId("oidc")
                .clientId(config.settings().clientId())
                .clientSecret(config.clientSecret())
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .scope(Arrays.stream(config.settings().scopes().trim().split("\\s+")).filter(s -> !s.isBlank()).toArray(String[]::new))
                .clientName(config.settings().loginLabel())
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .build();
        cached = built;
        cacheKey = key;
        return built;
    }
}
