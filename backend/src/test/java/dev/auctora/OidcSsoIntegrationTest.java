package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.auctora.oauth.OidcClientRegistrationRepository;
import dev.auctora.service.OidcLoginService;
import dev.auctora.service.OidcSettingsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OidcSsoIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private OidcLoginService oidcLogin;

    @Autowired
    private OidcSettingsService oidcSettings;

    @Autowired
    private OidcClientRegistrationRepository registrations;

    @Autowired
    @Qualifier("bootstrapJdbcClient")
    private JdbcClient bootstrap;

    @Test
    void ownerConfiguresOidcAndOneTimeExchangeIssuesStatelessHumanJwt() throws Exception {
        JsonNode options = mapper.readTree(mockMvc.perform(get("/api/public/auth-options"))
                .andReturn().getResponse().getContentAsString());
        assertThat(options.get("oidcEnabled").asBoolean()).isFalse();
        assertThat(options.get("oidcStartUrl").asText()).isEqualTo("/oauth2/authorization/oidc");

        String signup = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"SSO Owner\",\"email\":\"sso-owner-"
                                + UUID.randomUUID() + "@example.com\",\"password\":\"correct-horse-42\"}"))
                .andReturn().getResponse().getContentAsString();
        String owner = mapper.readTree(signup).get("token").asText();
        String email = mapper.readTree(signup).get("user").get("email").asText();
        bootstrap.sql("UPDATE memberships SET role = 'OWNER' WHERE user_id = (SELECT id FROM users WHERE email = :email)")
                .param("email", email).update();

        // Non-owner cannot inspect or change OIDC IdP settings.
        JsonNode otherSignup = mapper.readTree(mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Other\",\"email\":\"sso-other-" + UUID.randomUUID()
                                + "@example.com\",\"password\":\"correct-horse-42\"}"))
                .andReturn().getResponse().getContentAsString());
        String otherToken = otherSignup.get("token").asText();
        assertThat(mockMvc.perform(get("/api/oidc/settings").header("Authorization", "Bearer " + otherToken))
                .andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mockMvc.perform(put("/api/oidc/settings")
                        .header("Authorization", "Bearer " + otherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andReturn().getResponse().getStatus()).isEqualTo(403);

        MvcResult saved = mockMvc.perform(put("/api/oidc/settings")
                        .header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "enabled", true, "issuerUri", "https://idp.example.com",
                                "clientId", "client-123", "clientSecret", "secret-456",
                                "loginLabel", "Company SSO"))))
                .andReturn();
        assertThat(saved.getResponse().getStatus()).isEqualTo(200);
        JsonNode view = mapper.readTree(saved.getResponse().getContentAsString());
        assertThat(view.get("enabled").asBoolean()).isTrue();
        assertThat(view.get("clientSecretConfigured").asBoolean()).isTrue();
        assertThat(view.has("clientSecret")).isFalse();
        assertThat(view.toString()).doesNotContain("secret-456");
        assertThat(mapper.readTree(mockMvc.perform(get("/api/public/auth-options"))
                .andReturn().getResponse().getContentAsString()).get("oidcLabel").asText()).isEqualTo("Company SSO");

        try {
            String ssoEmail = "sso-" + UUID.randomUUID() + "@example.com";
            OidcIdToken idToken = new OidcIdToken("id-token-value", Instant.now(), Instant.now().plusSeconds(300),
                    Map.of("sub", "provider-subject", "email", ssoEmail, "name", "SSO User", "email_verified", true));
            DefaultOidcUser oidcUser = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), idToken);
            String code = oidcLogin.complete(oidcUser);
            assertThat(code).isNotBlank();

            MvcResult exchanged = mockMvc.perform(post("/api/auth/oidc/exchange")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of("code", code))))
                    .andReturn();
            assertThat(exchanged.getResponse().getStatus()).isEqualTo(200);
            JsonNode result = mapper.readTree(exchanged.getResponse().getContentAsString());
            assertThat(result.get("user").get("email").asText()).isEqualTo(ssoEmail);
            assertThat(result.get("activeWorkspaceId").asText()).isNotBlank();
            String token = result.get("token").asText();
            assertThat(mapper.readTree(java.util.Base64.getUrlDecoder().decode(token.split("\\.")[1]))
                    .get("typ").asText()).isEqualTo("human");
            assertThat(mockMvc.perform(get("/api/me").header("Authorization", "Bearer " + token))
                    .andReturn().getResponse().getStatus()).isEqualTo(200);

            MvcResult replay = mockMvc.perform(post("/api/auth/oidc/exchange")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of("code", code))))
                    .andReturn();
            assertThat(replay.getResponse().getStatus()).isEqualTo(401);
            assertThat(mapper.readTree(replay.getResponse().getContentAsString()).get("error").asText())
                    .isEqualTo("invalid_oidc_code");
        } finally {
            mockMvc.perform(put("/api/oidc/settings")
                    .header("Authorization", "Bearer " + owner)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"enabled\":false}")).andReturn();
        }
    }

    @Test
    void clientRegistrationUsesDiscoveredIssuerMetadata() throws Exception {
        HttpServer discovery = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        discovery.createContext("/issuer/.well-known/openid-configuration", exchange -> {
            String base = "http://127.0.0.1:" + discovery.getAddress().getPort();
            String body = mapper.writeValueAsString(Map.of(
                    "issuer", base + "/issuer",
                    "authorization_endpoint", base + "/authorize",
                    "token_endpoint", base + "/token",
                    "jwks_uri", base + "/jwks",
                    "response_types_supported", List.of("code"),
                    "subject_types_supported", List.of("public"),
                    "id_token_signing_alg_values_supported", List.of("RS256")));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        discovery.start();
        try {
            String signup = mockMvc.perform(post("/api/auth/signup")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"IdP Admin\",\"email\":\"idp-" + UUID.randomUUID()
                                    + "@example.com\",\"password\":\"correct-horse-42\"}"))
                    .andReturn().getResponse().getContentAsString();
            String owner = mapper.readTree(signup).get("token").asText();
            String email = mapper.readTree(signup).get("user").get("email").asText();
            bootstrap.sql("UPDATE memberships SET role = 'OWNER' WHERE user_id = (SELECT id FROM users WHERE email = :email)")
                    .param("email", email).update();
            String base = "http://127.0.0.1:" + discovery.getAddress().getPort();
            assertThat(mockMvc.perform(put("/api/oidc/settings")
                            .header("Authorization", "Bearer " + owner)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of(
                                    "enabled", true, "issuerUri", base + "/issuer",
                                    "clientId", "client-123", "clientSecret", "secret-456"))))
                    .andReturn().getResponse().getStatus()).isEqualTo(200);
            var registration = registrations.findByRegistrationId("oidc");
            assertThat(registration).isNotNull();
            assertThat(registration.getProviderDetails().getAuthorizationUri()).isEqualTo(base + "/authorize");
            assertThat(registration.getProviderDetails().getTokenUri()).isEqualTo(base + "/token");
            assertThat(registration.getRedirectUri()).isEqualTo("{baseUrl}/login/oauth2/code/{registrationId}");
            assertThat(registration.getScopes()).contains("openid", "email");
        } finally {
            oidcSettings.update(new OidcSettingsService.Update(false, null, null, null, null, null, null, null, null), "test");
            discovery.stop(0);
        }
    }
}
