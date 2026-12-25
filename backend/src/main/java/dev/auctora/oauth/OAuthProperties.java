package dev.auctora.oauth;

/** Configuration holder for an OWNER-configured OAuth provider (loaded from DB, not env). */
public class OAuthProperties {
    private OAuthProperties() {
    }

    public static class Provider {
        private String clientId = "";
        private String clientSecret = "";
        private String scopes = "";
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
