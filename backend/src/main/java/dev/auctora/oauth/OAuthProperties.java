package dev.auctora.oauth;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.HashMap;
import java.util.Map;

/** Configuration for pluggable OAuth 2.0 authorization-code connectors (BYO OAuth app credentials). */
@ConfigurationProperties(prefix = "auctora.oauth")
public class OAuthProperties {
    /** Public callback URL; when blank it is derived from the incoming request. */
    private String redirectUri = "";
    private long stateTtlSeconds = 600;
    private final Map<String, Provider> providers = new HashMap<>();

    public String getRedirectUri() {
        return redirectUri;
    }

    public void setRedirectUri(String redirectUri) {
        this.redirectUri = redirectUri;
    }

    public long getStateTtlSeconds() {
        return stateTtlSeconds;
    }

    public void setStateTtlSeconds(long stateTtlSeconds) {
        this.stateTtlSeconds = stateTtlSeconds;
    }

    public Map<String, Provider> getProviders() {
        return providers;
    }

    public static class Provider {
        private String clientId = "";
        private String clientSecret = "";
        private String scopes = "read:user";
        private String authorizeUrl = "";
        private String tokenUrl = "";
        private String revokeUrl = "";
        private String userInfoUrl = "";
        private String apiBaseUrl = "";

        public String getClientId() { return clientId; }
        public void setClientId(String clientId) { this.clientId = clientId; }
        public String getClientSecret() { return clientSecret; }
        public void setClientSecret(String clientSecret) { this.clientSecret = clientSecret; }
        public String getScopes() { return scopes; }
        public void setScopes(String scopes) { this.scopes = scopes; }
        public String getAuthorizeUrl() { return authorizeUrl; }
        public void setAuthorizeUrl(String authorizeUrl) { this.authorizeUrl = authorizeUrl; }
        public String getTokenUrl() { return tokenUrl; }
        public void setTokenUrl(String tokenUrl) { this.tokenUrl = tokenUrl; }
        public String getRevokeUrl() { return revokeUrl; }
        public void setRevokeUrl(String revokeUrl) { this.revokeUrl = revokeUrl; }
        public String getUserInfoUrl() { return userInfoUrl; }
        public void setUserInfoUrl(String userInfoUrl) { this.userInfoUrl = userInfoUrl; }
        public String getApiBaseUrl() { return apiBaseUrl; }
        public void setApiBaseUrl(String apiBaseUrl) { this.apiBaseUrl = apiBaseUrl; }
    }
}
