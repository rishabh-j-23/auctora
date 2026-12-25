package dev.auctora.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

/** Discovers the BYO OIDC provider via issuer metadata only when SSO is enabled. */
@Configuration
@ConditionalOnProperty(prefix = "auctora.oidc", name = "enabled", havingValue = "true")
public class OidcConfig {
    @Bean
    public ClientRegistrationRepository clientRegistrationRepository(OidcProperties properties) {
        if (properties.getIssuerUri().isBlank() || properties.getClientId().isBlank()
                || properties.getClientSecret().isBlank()) {
            throw new IllegalStateException("AUCTORA_OIDC_ISSUER_URI, AUCTORA_OIDC_CLIENT_ID and "
                    + "AUCTORA_OIDC_CLIENT_SECRET are required when AUCTORA_OIDC_ENABLED=true");
        }
        ClientRegistration.Builder builder = ClientRegistrations.fromIssuerLocation(properties.getIssuerUri())
                .registrationId("oidc")
                .clientId(properties.getClientId())
                .clientSecret(properties.getClientSecret())
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .scope(properties.getScopes().trim().split("\\s+"))
                .clientName(properties.getLoginLabel());
        if (properties.getRedirectUri().isBlank()) {
            builder.redirectUri("{baseUrl}/login/oauth2/code/{registrationId}");
        } else {
            builder.redirectUri(properties.getRedirectUri());
        }
        return new InMemoryClientRegistrationRepository(builder.build());
    }
}
