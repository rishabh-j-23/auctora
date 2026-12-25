package dev.auctora.config;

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

/**
 * Dashboard-editable instance configuration persisted in {@code instance_settings}.
 * Environment variables supply the initial defaults; a saved dashboard override takes precedence
 * for all runtime consumers until cleared. Deployment secrets (JWT/master/DB), Spring profile,
 * CORS origins and PostgreSQL RLS remain environment-only.
 */
@Service
public class InstanceSettingsService {
    private static final Logger log = LoggerFactory.getLogger(InstanceSettingsService.class);
    private static final String ROW_ID = "default";

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final AppProperties defaults;
    private volatile Config current;

    public InstanceSettingsService(JdbcClient jdbc, ObjectMapper mapper, AppProperties defaults) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.defaults = defaults;
    }

    public Config get() {
        Config value = current;
        if (value == null) {
            synchronized (this) {
                if (current == null) {
                    current = load();
                }
                value = current;
            }
        }
        return value;
    }

    @Transactional
    public SettingsView update(SettingsUpdate request, String userId) {
        if (request == null) {
            throw ApiException.badRequest("invalid_settings", "Settings payload is required.");
        }
        Config base = get();
        int tokenTtl = between(request.tokenTtlSeconds(), base.tokenTtlSeconds(), 60, 86_400, "tokenTtlSeconds");
        int approvalTtl = between(request.approvalTtlSeconds(), base.approvalTtlSeconds(), 30, 86_400, "approvalTtlSeconds");
        int maxDepth = between(request.delegationMaxDepth(), base.delegationMaxDepth(), 1, 8, "delegationMaxDepth");
        boolean dpop = request.dpopEnabled() == null ? base.dpopEnabled() : request.dpopEnabled();
        boolean rateEnabled = request.rateLimitEnabled() == null ? base.rateLimitEnabled() : request.rateLimitEnabled();
        int window = between(request.rateLimitWindowSeconds(), base.rateLimitWindowSeconds(), 10, 3600, "rateLimitWindowSeconds");
        int authRate = between(request.authPerMinute(), base.authPerMinute(), 1, 10_000, "authPerMinute");
        int exchangeRate = between(request.tokenExchangePerMinute(), base.tokenExchangePerMinute(), 1, 10_000, "tokenExchangePerMinute");
        int gatewayRate = between(request.gatewayPerMinute(), base.gatewayPerMinute(), 1, 50_000, "gatewayPerMinute");
        int apiRate = between(request.apiPerMinute(), base.apiPerMinute(), 1, 50_000, "apiPerMinute");
        int maxBody = between(request.maxBodyBytes(), base.maxBodyBytes(), 4096, 2_000_000, "maxBodyBytes");
        String exportUrl = request.auditExportUrl() == null ? base.auditExportUrl() : request.auditExportUrl().trim();
        validateExportUrl(exportUrl);
        String exportSecret = (request.auditExportSecret() == null || request.auditExportSecret().isBlank())
                ? base.auditExportSecret()
                : request.auditExportSecret();
        int exportInterval = between(request.auditExportIntervalSeconds(), base.auditExportIntervalSeconds(), 10, 86_400, "auditExportIntervalSeconds");
        int exportInitialDelay = between(request.auditExportInitialDelaySeconds(), base.auditExportInitialDelaySeconds(), 0, 86_400, "auditExportInitialDelaySeconds");
        int exportBatch = between(request.auditExportBatchSize(), base.auditExportBatchSize(), 1, 1000, "auditExportBatchSize");
        String oauthRedirectUri = request.oauthRedirectUri() == null
                ? base.oauthRedirectUri() : request.oauthRedirectUri().trim();
        int oauthStateTtl = between(request.oauthStateTtlSeconds(), base.oauthStateTtlSeconds(), 30, 3600, "oauthStateTtlSeconds");

        Config updated = new Config(tokenTtl, approvalTtl, maxDepth, dpop,
                rateEnabled, window, authRate, exchangeRate, gatewayRate, apiRate,
                maxBody, exportUrl, exportSecret, exportInterval, exportInitialDelay, exportBatch,
                oauthRedirectUri, oauthStateTtl);
        String json = toJson(updated);
        jdbc.sql("DELETE FROM instance_settings WHERE id = :id").param("id", ROW_ID).update();
        jdbc.sql("INSERT INTO instance_settings (id, config, updated_by, updated_at) VALUES (:id, :config, :by, :at)")
                .param("id", ROW_ID)
                .param("config", json)
                .param("by", userId)
                .param("at", Ids.now())
                .update();
        current = updated;
        log.info("Instance settings updated by user {}", userId);
        return view(updated);
    }

    /** Removes any dashboard override so environment defaults apply again. */
    @Transactional
    public synchronized void resetToEnvironment() {
        jdbc.sql("DELETE FROM instance_settings WHERE id = :id").param("id", ROW_ID).update();
        current = fromDefaults();
    }

    public SettingsView view() {
        return view(get());
    }

    private SettingsView view(Config c) {
        return new SettingsView(c.tokenTtlSeconds(), c.approvalTtlSeconds(), c.delegationMaxDepth(), c.dpopEnabled(),
                c.rateLimitEnabled(), c.rateLimitWindowSeconds(), c.authPerMinute(), c.tokenExchangePerMinute(),
                c.gatewayPerMinute(), c.apiPerMinute(), c.maxBodyBytes(), c.auditExportUrl(),
                !c.auditExportSecret().isBlank(), c.auditExportIntervalSeconds(),
                c.auditExportInitialDelaySeconds(), c.auditExportBatchSize(),
                c.oauthRedirectUri(), c.oauthStateTtlSeconds());
    }

    private Config load() {
        Optional<String> stored = jdbc.sql("SELECT config FROM instance_settings WHERE id = :id")
                .param("id", ROW_ID)
                .query(String.class)
                .optional();
        if (stored.isEmpty()) {
            return fromDefaults();
        }
        try {
            return mapper.readValue(stored.get(), Config.class);
        } catch (JsonProcessingException ex) {
            log.warn("Corrupt instance_settings row; falling back to environment defaults", ex);
            return fromDefaults();
        }
    }

    private Config fromDefaults() {
        AppProperties.RateLimit r = defaults.getRateLimit();
        AppProperties.Request req = defaults.getRequest();
        AppProperties.AuditExport e = defaults.getAuditExport();
        return new Config((int) defaults.getTokenTtlSeconds(), (int) defaults.getApprovalTtlSeconds(),
                defaults.getDelegationMaxDepth(), defaults.isDpopEnabled(),
                r.isEnabled(), (int) r.getWindowSeconds(), r.getAuthPerMinute(), r.getTokenExchangePerMinute(),
                r.getGatewayPerMinute(), r.getApiPerMinute(), req.getMaxBodyBytes(),
                e.getUrl(), e.getSecret(), (int) e.getIntervalSeconds(), (int) e.getInitialDelaySeconds(),
                e.getBatchSize(), "", 600);
    }

    private String toJson(Config c) {
        try {
            return mapper.writeValueAsString(c);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int between(Integer supplied, int fallback, int min, int max, String name) {
        int value = supplied == null ? fallback : supplied;
        if (value < min || value > max) {
            throw ApiException.badRequest("invalid_settings",
                    name + " must be between " + min + " and " + max + ".");
        }
        return value;
    }

    private static void validateExportUrl(String url) {
        if (url.isBlank()) return;
        if (!url.startsWith("https://") && !url.startsWith("http://localhost:")
                && !url.startsWith("http://127.0.0.1:")) {
            throw ApiException.badRequest("invalid_settings",
                    "auditExportUrl must use HTTPS (loopback HTTP allowed for local testing).");
        }
    }

    /** Internal runtime configuration; contains the write-only audit-export secret. */
    public record Config(
            int tokenTtlSeconds, int approvalTtlSeconds, int delegationMaxDepth, boolean dpopEnabled,
            boolean rateLimitEnabled, int rateLimitWindowSeconds, int authPerMinute,
            int tokenExchangePerMinute, int gatewayPerMinute, int apiPerMinute, int maxBodyBytes,
            String auditExportUrl, String auditExportSecret, int auditExportIntervalSeconds,
            int auditExportInitialDelaySeconds, int auditExportBatchSize,
            String oauthRedirectUri, int oauthStateTtlSeconds) {
    }

    /** Public API/DTO: never exposes the audit-export secret. */
    public record SettingsView(
            int tokenTtlSeconds, int approvalTtlSeconds, int delegationMaxDepth, boolean dpopEnabled,
            boolean rateLimitEnabled, int rateLimitWindowSeconds, int authPerMinute,
            int tokenExchangePerMinute, int gatewayPerMinute, int apiPerMinute, int maxBodyBytes,
            String auditExportUrl, boolean auditExportSecretConfigured, int auditExportIntervalSeconds,
            int auditExportInitialDelaySeconds, int auditExportBatchSize,
            String oauthRedirectUri, int oauthStateTtlSeconds) {
    }

    public record SettingsUpdate(
            Integer tokenTtlSeconds, Integer approvalTtlSeconds, Integer delegationMaxDepth, Boolean dpopEnabled,
            Boolean rateLimitEnabled, Integer rateLimitWindowSeconds, Integer authPerMinute,
            Integer tokenExchangePerMinute, Integer gatewayPerMinute, Integer apiPerMinute, Integer maxBodyBytes,
            String auditExportUrl, String auditExportSecret, Integer auditExportIntervalSeconds,
            Integer auditExportInitialDelaySeconds, Integer auditExportBatchSize,
            String oauthRedirectUri, Integer oauthStateTtlSeconds) {
    }
}
