package dev.auctora.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Application settings bound from the {@code auctora.*} namespace. Defaults are intentionally
 * development-safe (blank CORS origin, no extra dev origins); the {@code dev} and {@code prod}
 * profiles in {@code application-dev.yml} / {@code application-prod.yml} supply real values.
 */
@ConfigurationProperties(prefix = "auctora")
public class AppProperties {
    private String jwtSecret = "auctora-dev-jwt-secret-change-me";
    private String masterKey = "auctora-dev-master-key-change-me";
    private long tokenTtlSeconds = 900;
    private long approvalTtlSeconds = 300;
    private String frontendOrigin = "";
    private boolean devCors = false;
    private boolean trustProxyHeaders = false;
    private boolean rlsEnabled = true;
    private boolean dpopEnabled = false;
    private int delegationMaxDepth = 3;
    private final RateLimit rateLimit = new RateLimit();
    private final Request request = new Request();
    private final AuditExport auditExport = new AuditExport();

    public String getJwtSecret() {
        return jwtSecret;
    }

    public void setJwtSecret(String jwtSecret) {
        this.jwtSecret = jwtSecret;
    }

    public String getMasterKey() {
        return masterKey;
    }

    public void setMasterKey(String masterKey) {
        this.masterKey = masterKey;
    }

    public long getTokenTtlSeconds() {
        return tokenTtlSeconds;
    }

    public void setTokenTtlSeconds(long tokenTtlSeconds) {
        this.tokenTtlSeconds = tokenTtlSeconds;
    }

    public long getApprovalTtlSeconds() {
        return approvalTtlSeconds;
    }

    public void setApprovalTtlSeconds(long approvalTtlSeconds) {
        this.approvalTtlSeconds = approvalTtlSeconds;
    }

    public String getFrontendOrigin() {
        return frontendOrigin;
    }

    public void setFrontendOrigin(String frontendOrigin) {
        this.frontendOrigin = frontendOrigin;
    }

    /** When true (dev profile only), the Vite dev-server origins are added to the CORS allowlist. */
    public boolean isDevCors() {
        return devCors;
    }

    public void setDevCors(boolean devCors) {
        this.devCors = devCors;
    }

    /** Only enable when Auctora runs behind a trusted reverse proxy that sets X-Forwarded-For. */
    public boolean isTrustProxyHeaders() {
        return trustProxyHeaders;
    }

    public void setTrustProxyHeaders(boolean trustProxyHeaders) {
        this.trustProxyHeaders = trustProxyHeaders;
    }

    /** When true (PostgreSQL dev/prod), runtime queries drop to the RLS-enforced auctora_app role. */
    public boolean isRlsEnabled() {
        return rlsEnabled;
    }

    public void setRlsEnabled(boolean rlsEnabled) {
        this.rlsEnabled = rlsEnabled;
    }

    /** When true, agent token exchange and gateway calls require a valid DPoP proof bound to cnf.jkt. */
    public boolean isDpopEnabled() {
        return dpopEnabled;
    }

    public void setDpopEnabled(boolean dpopEnabled) {
        this.dpopEnabled = dpopEnabled;
    }

    /** Maximum delegation chain depth (root token = depth 1). */
    public int getDelegationMaxDepth() {
        return delegationMaxDepth;
    }

    public void setDelegationMaxDepth(int delegationMaxDepth) {
        this.delegationMaxDepth = delegationMaxDepth;
    }

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public Request getRequest() {
        return request;
    }

    public AuditExport getAuditExport() {
        return auditExport;
    }

    public static class RateLimit {
        private boolean enabled = true;
        private long windowSeconds = 60;
        private int authPerMinute = 60;
        private int tokenExchangePerMinute = 60;
        private int gatewayPerMinute = 300;
        private int apiPerMinute = 600;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getWindowSeconds() {
            return windowSeconds;
        }

        public void setWindowSeconds(long windowSeconds) {
            this.windowSeconds = windowSeconds;
        }

        public int getAuthPerMinute() {
            return authPerMinute;
        }

        public void setAuthPerMinute(int authPerMinute) {
            this.authPerMinute = authPerMinute;
        }

        public int getTokenExchangePerMinute() {
            return tokenExchangePerMinute;
        }

        public void setTokenExchangePerMinute(int tokenExchangePerMinute) {
            this.tokenExchangePerMinute = tokenExchangePerMinute;
        }

        public int getGatewayPerMinute() {
            return gatewayPerMinute;
        }

        public void setGatewayPerMinute(int gatewayPerMinute) {
            this.gatewayPerMinute = gatewayPerMinute;
        }

        public int getApiPerMinute() {
            return apiPerMinute;
        }

        public void setApiPerMinute(int apiPerMinute) {
            this.apiPerMinute = apiPerMinute;
        }
    }

    public static class Request {
        private int maxBodyBytes = 262_144;

        public int getMaxBodyBytes() {
            return maxBodyBytes;
        }

        public void setMaxBodyBytes(int maxBodyBytes) {
            this.maxBodyBytes = maxBodyBytes;
        }
    }

    public static class AuditExport {
        /** Optional HTTPS endpoint for signed NDJSON batch pushes; blank disables the exporter. */
        private String url = "";
        /** Optional standalone HMAC secret for the receiving SIEM (defaults to master-key-derived key). */
        private String secret = "";
        private long intervalSeconds = 300;
        private long initialDelaySeconds = 60;
        private int batchSize = 500;

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public long getIntervalSeconds() {
            return intervalSeconds;
        }

        public void setIntervalSeconds(long intervalSeconds) {
            this.intervalSeconds = intervalSeconds;
        }

        public long getInitialDelaySeconds() {
            return initialDelaySeconds;
        }

        public void setInitialDelaySeconds(long initialDelaySeconds) {
            this.initialDelaySeconds = initialDelaySeconds;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }
    }
}
