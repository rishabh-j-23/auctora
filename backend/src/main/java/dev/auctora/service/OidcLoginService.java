package dev.auctora.service;

import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Optional;

/**
 * Bridges an OIDC/SSO login to Auctora's stateless human JWT via a one-time, 60-second,
 * SHA-256-hashed exchange code. The browser never receives an ID token or password.
 */
@Service
public class OidcLoginService {
    private final OidcSettingsService settings;
    private final AuthService authService;
    private final JdbcClient bootstrap;

    public OidcLoginService(OidcSettingsService settings, AuthService authService,
                            @Qualifier("bootstrapJdbcClient") JdbcClient bootstrap) {
        this.settings = settings;
        this.authService = authService;
        this.bootstrap = bootstrap;
    }

    public String complete(OidcUser oidcUser) {
        OidcSettingsService.Settings config = settings.get().settings();
        if (!config.enabled()) {
            throw ApiException.unauthorized("oidc_disabled", "OIDC/SSO is disabled.");
        }
        String email = firstNonBlank(oidcUser.getClaimAsString(config.emailClaim()), oidcUser.getEmail());
        if (email == null || !email.contains("@")) {
            throw ApiException.unauthorized("oidc_missing_email",
                    "The identity provider did not provide an email address.");
        }
        final String normalizedEmail = email.trim().toLowerCase();
        String name = firstNonBlank(oidcUser.getClaimAsString(config.nameClaim()),
                oidcUser.getName(), normalizedEmail.split("@")[0]);

        Optional<String> existing = bootstrap.sql("SELECT id FROM users WHERE email = :email")
                .param("email", normalizedEmail).query(String.class).optional();
        String userId = existing.orElseGet(() -> {
            if (!config.autoProvision()) {
                throw ApiException.unauthorized("oidc_user_not_found",
                        "No Auctora account exists for " + normalizedEmail + ".");
            }
            return authService.provisionSsoUser(name, normalizedEmail);
        });

        String code = CryptoService.randomSecret("", 32);
        OffsetDateTime now = Ids.now();
        bootstrap.sql("INSERT INTO oidc_login_codes (code_hash, user_id, expires_at, created_at) "
                        + "VALUES (:hash, :user, :exp, :at)")
                .param("hash", CryptoService.sha256Hex(code))
                .param("user", userId)
                .param("exp", now.plusSeconds(60))
                .param("at", now)
                .update();
        return code;
    }

    @Transactional("bootstrapTransactionManager")
    public AuthService.AuthResult exchange(String code) {
        if (code == null || code.isBlank()) {
            throw ApiException.unauthorized("invalid_oidc_code", "Missing OIDC login code.");
        }
        String hash = CryptoService.sha256Hex(code);
        Optional<String> userId = bootstrap.sql(
                        "SELECT user_id FROM oidc_login_codes WHERE code_hash = :hash AND expires_at > :now")
                .param("hash", hash)
                .param("now", Ids.now())
                .query(String.class)
                .optional();
        int removed = bootstrap.sql("DELETE FROM oidc_login_codes WHERE code_hash = :hash")
                .param("hash", hash).update();
        if (userId.isEmpty() || removed == 0) {
            throw ApiException.unauthorized("invalid_oidc_code", "OIDC login code is invalid or expired.");
        }
        return authService.authResultForUser(userId.get());
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return null;
    }
}
