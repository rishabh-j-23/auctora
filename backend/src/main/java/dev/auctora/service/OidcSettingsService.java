package dev.auctora.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/** OWNER-managed OIDC IdP configuration; client secret is encrypted with the master key. */
@Service
public class OidcSettingsService {
    private static final Logger log = LoggerFactory.getLogger(OidcSettingsService.class);
    private static final String ROW_ID = "default";
    private static final String SECRET_CONTEXT = "oidc-client-secret";

    private final JdbcClient jdbc;
    private final CryptoService crypto;
    private final ObjectMapper mapper;
    private volatile Internal current;

    public OidcSettingsService(JdbcClient jdbc, CryptoService crypto, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.mapper = mapper;
    }

    public Internal get() {
        Internal value = current;
        if (value == null) {
            synchronized (this) {
                if (current == null) current = load();
                value = current;
            }
        }
        return value;
    }

    public PublicView view() {
        Internal c = get();
        return new PublicView(c.settings().enabled(), c.settings().issuerUri(), c.settings().clientId(),
                c.settings().scopes(), c.settings().emailClaim(), c.settings().nameClaim(),
                c.settings().autoProvision(), c.settings().loginLabel(),
                !c.clientSecret().isBlank());
    }

    @Transactional
    public synchronized PublicView update(Update request, String userId) {
        if (request == null) throw ApiException.badRequest("invalid_oidc_settings", "Settings payload required.");
        Internal base = get();
        boolean enabled = request.enabled() != null ? request.enabled() : base.settings().enabled();
        String issuer = request.issuerUri() == null ? base.settings().issuerUri() : request.issuerUri().trim();
        String clientId = request.clientId() == null ? base.settings().clientId() : request.clientId().trim();
        String scopes = request.scopes() == null ? base.settings().scopes() : request.scopes().trim();
        String emailClaim = request.emailClaim() == null ? base.settings().emailClaim() : request.emailClaim().trim();
        String nameClaim = request.nameClaim() == null ? base.settings().nameClaim() : request.nameClaim().trim();
        boolean autoProvision = request.autoProvision() != null ? request.autoProvision() : base.settings().autoProvision();
        String loginLabel = request.loginLabel() == null ? base.settings().loginLabel() : request.loginLabel().trim();

        if (enabled) {
            if (!issuer.startsWith("https://") && !issuer.startsWith("http://localhost:")
                    && !issuer.startsWith("http://127.0.0.1:")) {
                throw ApiException.badRequest("invalid_oidc_settings",
                        "issuerUri must use HTTPS (loopback HTTP allowed for local testing).");
            }
            if (clientId.isBlank()) {
                throw ApiException.badRequest("invalid_oidc_settings", "clientId is required when OIDC is enabled.");
            }
        }
        String secret = request.clientSecret() == null || request.clientSecret().isBlank()
                ? base.clientSecret()
                : request.clientSecret();
        if (enabled && secret.isBlank()) {
            throw ApiException.badRequest("invalid_oidc_settings", "clientSecret is required when OIDC is enabled.");
        }

        Settings publicSettings = new Settings(enabled, issuer, clientId,
                scopes.isBlank() ? "openid profile email" : scopes,
                emailClaim.isBlank() ? "email" : emailClaim,
                nameClaim.isBlank() ? "name" : nameClaim,
                autoProvision, loginLabel.isBlank() ? "Sign in with SSO" : loginLabel);
        Internal next = new Internal(publicSettings, secret);
        String json = toJson(next);
        jdbc.sql("DELETE FROM oidc_settings WHERE id = :id").param("id", ROW_ID).update();
        jdbc.sql("INSERT INTO oidc_settings (id, config, updated_by, updated_at) VALUES (:id, :config, :by, :at)")
                .param("id", ROW_ID).param("config", json).param("by", userId).param("at", Ids.now()).update();
        current = next;
        log.info("OIDC settings updated by user {}", userId);
        return view();
    }

    private Internal load() {
        Optional<String> stored = jdbc.sql("SELECT config FROM oidc_settings WHERE id = :id")
                .param("id", ROW_ID).query(String.class).optional();
        if (stored.isEmpty()) {
            return new Internal(new Settings(false, "", "", "openid profile email", "email", "name",
                    true, "Sign in with SSO"), "");
        }
        try {
            Internal loaded = mapper.readValue(stored.get(), Internal.class);
            String secret = loaded.clientSecret().isBlank() ? "" : crypto.decrypt(SECRET_CONTEXT, loaded.clientSecret());
            return new Internal(loaded.settings(), secret);
        } catch (JsonProcessingException ex) {
            log.warn("Corrupt oidc_settings row; falling back to disabled", ex);
            return new Internal(new Settings(false, "", "", "openid profile email", "email", "name",
                    true, "Sign in with SSO"), "");
        }
    }

    private String toJson(Internal value) {
        String cipher = value.clientSecret().isBlank() ? "" : crypto.encrypt(SECRET_CONTEXT, value.clientSecret());
        try {
            return mapper.writeValueAsString(new Internal(value.settings(), cipher));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Settings(boolean enabled, String issuerUri, String clientId, String scopes,
                           String emailClaim, String nameClaim, boolean autoProvision, String loginLabel) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Internal(Settings settings, String clientSecret) {
    }

    public record PublicView(boolean enabled, String issuerUri, String clientId, String scopes,
                             String emailClaim, String nameClaim, boolean autoProvision,
                             String loginLabel, boolean clientSecretConfigured) {
    }

    public record Update(Boolean enabled, String issuerUri, String clientId, String clientSecret,
                         String scopes, String emailClaim, String nameClaim, Boolean autoProvision,
                         String loginLabel) {
    }
}
