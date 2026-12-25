package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.auctora.config.OidcConfig;
import dev.auctora.config.OidcProperties;
import dev.auctora.service.OidcLoginService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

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

    @Test
    void oneTimeOidcExchangeProvisionsUserAndIssuesStatelessHumanJwt() throws Exception {
        JsonNode options = mapper.readTree(mockMvc.perform(get("/api/public/auth-options"))
                .andReturn().getResponse().getContentAsString());
        assertThat(options.get("oidcEnabled").asBoolean()).isFalse();
        assertThat(options.get("oidcStartUrl").asText()).isEqualTo("/oauth2/authorization/oidc");

        String email = "sso-" + UUID.randomUUID() + "@example.com";
        OidcIdToken idToken = new OidcIdToken("id-token-value", Instant.now(), Instant.now().plusSeconds(300),
                Map.of("sub", "provider-subject", "email", email, "name", "SSO User", "email_verified", true));
        DefaultOidcUser oidcUser = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), idToken);
        String code = oidcLogin.complete(oidcUser);
        assertThat(code).isNotBlank();

        MvcResult exchanged = mockMvc.perform(post("/api/auth/oidc/exchange")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("code", code))))
                .andReturn();
        assertThat(exchanged.getResponse().getStatus()).isEqualTo(200);
        JsonNode result = mapper.readTree(exchanged.getResponse().getContentAsString());
        assertThat(result.get("user").get("email").asText()).isEqualTo(email);
        assertThat(result.get("user").get("name").asText()).isEqualTo("SSO User");
        assertThat(result.get("activeWorkspaceId").asText()).isNotBlank();
        String token = result.get("token").asText();
        assertThat(mapper.readTree(java.util.Base64.getUrlDecoder().decode(token.split("\\.")[1]))
                .get("typ").asText()).isEqualTo("human");

        assertThat(mockMvc.perform(get("/api/me").header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getStatus()).isEqualTo(200);

        // Codes are single-use.
        MvcResult replay = mockMvc.perform(post("/api/auth/oidc/exchange")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("code", code))))
                .andReturn();
        assertThat(replay.getResponse().getStatus()).isEqualTo(401);
        assertThat(mapper.readTree(replay.getResponse().getContentAsString()).get("error").asText())
                .isEqualTo("invalid_oidc_code");
    }

    @Test
    void clientRegistrationUsesOidcDiscoveryMetadata() throws Exception {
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
            String base = "http://127.0.0.1:" + discovery.getAddress().getPort();
            OidcProperties props = new OidcProperties();
            props.setEnabled(true);
            props.setIssuerUri(base + "/issuer");
            props.setClientId("client-123");
            props.setClientSecret("secret-456");
            var registration = new OidcConfig().clientRegistrationRepository(props)
                    .findByRegistrationId("oidc");
            assertThat(registration).isNotNull();
            assertThat(registration.getProviderDetails().getAuthorizationUri()).isEqualTo(base + "/authorize");
            assertThat(registration.getProviderDetails().getTokenUri()).isEqualTo(base + "/token");
            assertThat(registration.getRedirectUri()).isEqualTo("{baseUrl}/login/oauth2/code/{registrationId}");
            assertThat(registration.getScopes()).contains("openid", "email");
        } finally {
            discovery.stop(0);
        }
    }
}
