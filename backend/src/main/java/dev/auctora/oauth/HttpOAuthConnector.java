package dev.auctora.oauth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Generic OAuth 2.0 authorization-code + PKCE connector driven by {@link OAuthProperties.Provider}. */
public class HttpOAuthConnector implements OAuthConnector {
    private static final Logger log = LoggerFactory.getLogger(HttpOAuthConnector.class);

    private final String provider;
    private final OAuthProperties.Provider config;
    private final RestClient http;
    private final ObjectMapper mapper;

    public HttpOAuthConnector(String provider, OAuthProperties.Provider config, ObjectMapper mapper) {
        this.provider = provider;
        this.config = config;
        this.mapper = mapper;
        this.http = RestClient.builder().build();
    }

    @Override
    public String provider() {
        return provider;
    }

    @Override
    public String authorizationUrl(String state, String codeChallenge, String redirectUri) {
        return UriComponentsBuilder.fromUriString(config.getAuthorizeUrl())
                .queryParam("response_type", "code")
                .queryParam("client_id", config.getClientId())
                .queryParam("redirect_uri", redirectUri)
                .queryParam("scope", config.getScopes())
                .queryParam("state", state)
                .queryParam("code_challenge", codeChallenge)
                .queryParam("code_challenge_method", "S256")
                .build()
                .encode()
                .toUriString();
    }

    @Override
    public OAuthConnector.OAuthTokens exchangeCode(String code, String codeVerifier, String redirectUri) {
        return postToken(Map.of(
                "grant_type", "authorization_code",
                "code", code,
                "redirect_uri", redirectUri,
                "code_verifier", codeVerifier));
    }

    @Override
    public OAuthConnector.OAuthTokens refresh(String refreshToken) {
        return postToken(Map.of(
                "grant_type", "refresh_token",
                "refresh_token", refreshToken));
    }

    @Override
    public void revoke(String accessToken, String refreshToken) {
        if (config.getRevokeUrl() == null || config.getRevokeUrl().isBlank()) {
            return;
        }
        try {
            http.post().uri(config.getRevokeUrl())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form(Map.of(
                            "token", refreshToken != null && !refreshToken.isBlank() ? refreshToken : accessToken,
                            "client_id", config.getClientId(),
                            "client_secret", config.getClientSecret())))
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ex) {
            log.warn("Best-effort OAuth revoke failed for provider {}", provider, ex);
        }
    }

    @Override
    public String accountLabel(String accessToken) {
        if (config.getUserInfoUrl() == null || config.getUserInfoUrl().isBlank() || accessToken == null) {
            return provider;
        }
        try {
            String body = http.get().uri(config.getUserInfoUrl())
                    .header("Authorization", "Bearer " + accessToken)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(String.class);
            JsonNode node = mapper.readTree(body);
            for (String field : new String[]{"login", "username", "name", "email"}) {
                if (node.hasNonNull(field) && !node.get(field).asText().isBlank()) {
                    return provider + ":" + node.get(field).asText();
                }
            }
        } catch (Exception ex) {
            log.debug("Could not fetch OAuth account label from {}", provider, ex);
        }
        return provider;
    }

    private OAuthConnector.OAuthTokens postToken(Map<String, String> params) {
        Map<String, String> body = new LinkedHashMap<>(params);
        body.put("client_id", config.getClientId());
        body.put("client_secret", config.getClientSecret());
        String response;
        try {
            response = http.post().uri(config.getTokenUrl())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form(body))
                    .retrieve()
                    .body(String.class);
        } catch (Exception ex) {
            throw ApiException.badRequest("oauth_exchange_failed",
                    "The " + provider + " token endpoint rejected the request.");
        }
        try {
            JsonNode node = mapper.readTree(response);
            if (node.hasNonNull("error")) {
                throw ApiException.badRequest("oauth_exchange_failed",
                        "The " + provider + " token endpoint returned: " + node.get("error").asText());
            }
            String access = node.path("access_token").asText();
            if (access.isBlank()) {
                throw ApiException.badRequest("oauth_exchange_failed", "No access token returned.");
            }
            String refresh = node.path("refresh_token").asText();
            long expiresIn = node.path("expires_in").asLong(3600);
            String scope = node.path("scope").asText(config.getScopes());
            return new OAuthConnector.OAuthTokens(
                    access, refresh.isBlank() ? null : refresh, expiresIn, scope);
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw ApiException.badRequest("oauth_exchange_failed", "Malformed OAuth token response.");
        }
    }

    private static String form(Map<String, String> values) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (entry.getValue() == null) continue;
            if (!sb.isEmpty()) sb.append('&');
            sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }
}
