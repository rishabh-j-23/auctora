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
}
