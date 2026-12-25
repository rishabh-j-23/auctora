package dev.auctora.oauth;

/** Pluggable OAuth 2.0 connector with PKCE and refresh-token support. */
public interface OAuthConnector {
    String provider();

    String authorizationUrl(String state, String codeChallenge, String redirectUri);

    OAuthTokens exchangeCode(String code, String codeVerifier, String redirectUri);

    OAuthTokens refresh(String refreshToken);

    /** Best-effort revocation at the provider; no-op when the provider has no revoke endpoint. */
    void revoke(String accessToken, String refreshToken);

    /** Human-readable account label for the connected credential hint (never a secret). */
    String accountLabel(String accessToken);

    record OAuthTokens(String accessToken, String refreshToken, long expiresInSeconds, String scope) {
    }
}
