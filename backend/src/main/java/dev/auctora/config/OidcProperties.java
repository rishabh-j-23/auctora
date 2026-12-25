package dev.auctora.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** BYO OIDC provider settings for human SSO (disabled unless enabled + issuer/client credentials set). */
@ConfigurationProperties(prefix = "auctora.oidc")
public class OidcProperties {
    private boolean enabled = false;
    private String issuerUri = "";
    private String clientId = "";
    private String clientSecret = "";
    private String redirectUri = "";
    private String scopes = "openid profile email";
    private String emailClaim = "email";
    private String nameClaim = "name";
    private boolean autoProvision = true;
    private String loginLabel = "Sign in with SSO";

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getIssuerUri() { return issuerUri; }
    public void setIssuerUri(String issuerUri) { this.issuerUri = issuerUri; }
    public String getClientId() { return clientId; }
    public void setClientId(String clientId) { this.clientId = clientId; }
    public String getClientSecret() { return clientSecret; }
    public void setClientSecret(String clientSecret) { this.clientSecret = clientSecret; }
    public String getRedirectUri() { return redirectUri; }
    public void setRedirectUri(String redirectUri) { this.redirectUri = redirectUri; }
    public String getScopes() { return scopes; }
    public void setScopes(String scopes) { this.scopes = scopes; }
    public String getEmailClaim() { return emailClaim; }
    public void setEmailClaim(String emailClaim) { this.emailClaim = emailClaim; }
    public String getNameClaim() { return nameClaim; }
    public void setNameClaim(String nameClaim) { this.nameClaim = nameClaim; }
    public boolean isAutoProvision() { return autoProvision; }
    public void setAutoProvision(boolean autoProvision) { this.autoProvision = autoProvision; }
    public String getLoginLabel() { return loginLabel; }
    public void setLoginLabel(String loginLabel) { this.loginLabel = loginLabel; }
}
