package dev.auctora.oauth;

import dev.auctora.service.OidcSettingsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.stereotype.Component;

import java.util.Arrays;

/** Dynamic OIDC client registration driven by OWNER settings; no restart or env change required. */
@Component
public class OidcClientRegistrationRepository implements ClientRegistrationRepository {
    private static final Logger log = LoggerFactory.getLogger(OidcClientRegistrationRepository.class);

    private final OidcSettingsService settings;
    private volatile ClientRegistration cached;
    private volatile Fingerprint fingerprint;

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
            fingerprint = null;
            return null;
        }
        Fingerprint next = new Fingerprint(config.settings().issuerUri(), config.settings().clientId(),
                config.clientSecret(), config.settings().scopes());
        ClientRegistration existing = cached;
        if (existing != null && next.equals(fingerprint)) return existing;
        try {
            ClientRegistration built = ClientRegistrations
                    .fromIssuerLocation(config.settings().issuerUri())
                    .registrationId("oidc")
                    .clientId(config.settings().clientId())
                    .clientSecret(config.clientSecret())
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .scope(Arrays.stream(config.settings().scopes().trim().split("\\s+"))
                            .filter(s -> !s.isBlank()).toArray(String[]::new))
                    .clientName(config.settings().loginLabel())
                    .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                    .build();
            cached = built;
            fingerprint = next;
            return built;
        } catch (Exception ex) {
            log.warn("Could not discover OIDC issuer {}; OIDC login is temporarily unavailable",
                    config.settings().issuerUri(), ex);
            cached = null;
            fingerprint = null;
            return null;
        }
    }

    private record Fingerprint(String issuerUri, String clientId, String clientSecret, String scopes) {
    }
}
