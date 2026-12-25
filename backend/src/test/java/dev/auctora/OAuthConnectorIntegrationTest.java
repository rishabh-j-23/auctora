package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.auctora.oauth.OAuthBroker;
import dev.auctora.service.CredentialService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OAuthConnectorIntegrationTest {
    private static final HttpServer MOCK_PROVIDER;
    private static final AtomicInteger TOKEN_ISSUES = new AtomicInteger();
    private static final AtomicInteger REFRESHES = new AtomicInteger();
    private static final AtomicInteger REVOCATIONS = new AtomicInteger();

    static {
        try {
            MOCK_PROVIDER = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            MOCK_PROVIDER.createContext("/token", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                boolean valid = body.contains("client_id=test-client") && body.contains("client_secret=test-secret");
                boolean refresh = body.contains("grant_type=refresh_token");
                if (refresh) REFRESHES.incrementAndGet();
                int n = TOKEN_ISSUES.incrementAndGet();
                String response = !valid
                        ? "{\"error\":\"invalid_client\"}"
                        : "{\"access_token\":\"gho_access_" + n + "\",\"refresh_token\":\"ghr_refresh_" + n
                        + "\",\"expires_in\":3600,\"scope\":\"read:user\"}";
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            MOCK_PROVIDER.createContext("/user", exchange -> {
                byte[] bytes = "{\"login\":\"octocat\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            MOCK_PROVIDER.createContext("/revoke", exchange -> {
                REVOCATIONS.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            });
            MOCK_PROVIDER.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("bootstrapJdbcClient")
    private org.springframework.jdbc.core.simple.JdbcClient bootstrap;

    @Autowired
    private dev.auctora.config.InstanceSettingsService settings;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private CredentialService credentials;

    @Autowired
    private OAuthBroker broker;

    @Test
    void connectsRefreshesAndRevokesOAuthTokensWithoutLeakingSecrets() throws Exception {
        String signup = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"OAuth Tester\",\"email\":\"oauth-"
                                + UUID.randomUUID() + "@example.com\",\"password\":\"correct-horse-42\"}"))
                .andReturn().getResponse().getContentAsString();
        String human = mapper.readTree(signup).get("token").asText();
        String ws = mapper.readTree(signup).get("activeWorkspaceId").asText();
        String email = mapper.readTree(signup).get("user").get("email").asText();
        // OWNER configures OAuth providers and the callback URL through the dashboard API.
        bootstrap.sql("UPDATE memberships SET role = 'OWNER' WHERE user_id = (SELECT id FROM users WHERE email = :email)")
                .param("email", email).update();
        String base = "http://127.0.0.1:" + MOCK_PROVIDER.getAddress().getPort();
        MvcResult configured = mockMvc.perform(put("/api/oauth/providers/github")
                        .header("Authorization", "Bearer " + human)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "clientId", "test-client", "clientSecret", "test-secret", "scopes", "read:user",
                                "authorizeUrl", base + "/authorize", "tokenUrl", base + "/token",
                                "userInfoUrl", base + "/user", "revokeUrl", base + "/revoke"))))
                .andReturn();
        assertThat(configured.getResponse().getStatus()).isEqualTo(200);
        assertThat(mockMvc.perform(put("/api/settings")
                        .header("Authorization", "Bearer " + human)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oauthRedirectUri\":\"http://localhost/api/oauth/callback\"}"))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        try {

        MvcResult started = mockMvc.perform(post("/api/workspaces/" + ws + "/oauth/github/start")
                        .header("Authorization", "Bearer " + human))
                .andReturn();
        assertThat(started.getResponse().getStatus()).isEqualTo(200);
        JsonNode start = mapper.readTree(started.getResponse().getContentAsString());
        assertThat(start.get("authorizationUrl").asText())
                .contains("code_challenge=", "state=" + start.get("state").asText(), "client_id=test-client");

        MvcResult callback = mockMvc.perform(get("/api/oauth/callback")
                        .param("code", "valid-code")
                        .param("state", start.get("state").asText()))
                .andReturn();
        assertThat(callback.getResponse().getStatus()).isEqualTo(302);
        assertThat(callback.getResponse().getHeader("Location")).contains("oauth=connected");
        String credentialId = callback.getResponse().getHeader("Location").split("credentialId=")[1].split("&")[0];

        String connections = mockMvc.perform(get("/api/workspaces/" + ws + "/oauth")
                        .header("Authorization", "Bearer " + human)).andReturn().getResponse().getContentAsString();
        assertThat(connections).contains("OAuth github:octocat");
        assertThat(connections).doesNotContain("gho_access_", "ghr_refresh_");

        String plaintext = credentials.resolve(ws, credentialId);
        assertThat(plaintext).contains("gho_access_", "ghr_refresh_");
        String audit = mockMvc.perform(get("/api/workspaces/" + ws + "/audit?limit=300")
                        .header("Authorization", "Bearer " + human)).andReturn().getResponse().getContentAsString();
        assertThat(audit).contains("oauth.connected").doesNotContain("gho_access_", "ghr_refresh_");

        // Force expiry and verify proactive refresh with rotation stored encrypted.
        JsonNode tokens = mapper.readTree(plaintext);
        String expired = mapper.writeValueAsString(Map.of(
                "provider", "github",
                "accessToken", tokens.get("accessToken").asText(),
                "refreshToken", tokens.get("refreshToken").asText(),
                "expiresAt", OffsetDateTime.now().minusMinutes(5).toString(),
                "scope", "read:user"));
        credentials.updateCiphertext(ws, credentialId, credentials.encrypt(ws, credentialId, expired), "•••• github");

        int beforeRefresh = REFRESHES.get();
        String fresh = broker.resolveForTool(ws, credentialId);
        assertThat(fresh).startsWith("gho_access_");
        assertThat(REFRESHES.get()).isEqualTo(beforeRefresh + 1);
        assertThat(credentials.resolve(ws, credentialId)).contains("expiresAt");
        assertThat(mockMvc.perform(get("/api/workspaces/" + ws + "/audit?limit=300")
                        .header("Authorization", "Bearer " + human)).andReturn().getResponse().getContentAsString())
                .contains("oauth.token_refreshed").doesNotContain("gho_access_", "ghr_refresh_");

        // State is single-use; replay fails with an error redirect.
        MvcResult replay = mockMvc.perform(get("/api/oauth/callback")
                        .param("code", "valid-code")
                        .param("state", start.get("state").asText()))
                .andReturn();
        assertThat(replay.getResponse().getHeader("Location")).contains("oauth_invalid_state");

        int beforeRevoke = REVOCATIONS.get();
        MvcResult disconnected = mockMvc.perform(delete("/api/workspaces/" + ws + "/oauth/github")
                        .header("Authorization", "Bearer " + human))
                .andReturn();
        assertThat(disconnected.getResponse().getStatus()).isEqualTo(200);
        assertThat(REVOCATIONS.get()).isEqualTo(beforeRevoke + 1);
        assertThat(mockMvc.perform(get("/api/workspaces/" + ws + "/oauth")
                        .header("Authorization", "Bearer " + human)).andReturn().getResponse().getContentAsString())
                .isEqualTo("[]");
        } finally {
            mockMvc.perform(delete("/api/oauth/providers/github")
                    .header("Authorization", "Bearer " + human)).andReturn();
            settings.resetToEnvironment();
        }
    }
}
