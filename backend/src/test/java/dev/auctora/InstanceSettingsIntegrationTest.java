package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.Ids;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InstanceSettingsIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("bootstrapJdbcClient")
    private JdbcClient jdbc;

    @Autowired
    private dev.auctora.config.InstanceSettingsService settings;

    @org.junit.jupiter.api.BeforeEach
    void clearSettingsOverrides() {
        jdbc.sql("DELETE FROM instance_settings").update();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void dashboardSettingsAreAdminEditableValidatedAndEffective() throws Exception {
        String signup = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Settings Admin\",\"email\":\"settings-"
                                + UUID.randomUUID() + "@example.com\",\"password\":\"correct-horse-42\"}"))
                .andReturn().getResponse().getContentAsString();
        String human = mapper.readTree(signup).get("token").asText();
        String ws = mapper.readTree(signup).get("activeWorkspaceId").asText();
        String humanEmail = mapper.readTree(signup).get("user").get("email").asText();
        mockMvc.perform(post("/api/workspaces/" + ws + "/demo/reset")
                        .header("Authorization", "Bearer " + human))
                .andReturn();
        // Promote to global OWNER so instance settings can be read/updated regardless of test order.
        jdbc.sql("UPDATE memberships SET role = 'OWNER' WHERE user_id = (SELECT id FROM users WHERE email = :email)")
                .param("email", humanEmail).update();

        // Create a non-admin member to check the global admin gate.
        String memberId = Ids.uuid();
        String memberEmail = "settings-member-" + UUID.randomUUID() + "@example.com";
        jdbc.sql("INSERT INTO users (id, email, name, password_hash, created_at) VALUES (:id, :email, 'Member', :hash, :at)")
                .param("id", memberId).param("email", memberEmail)
                .param("hash", new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("correct-horse-42"))
                .param("at", Ids.now()).update();
        jdbc.sql("INSERT INTO memberships (workspace_id, user_id, role, created_at) VALUES (:ws, :user, 'MEMBER', :at)")
                .param("ws", ws).param("user", memberId).param("at", Ids.now()).update();
        String memberToken = json(mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("email", memberEmail, "password", "correct-horse-42"))))
                .andReturn()).get("token").asText();

        try {
            JsonNode defaults = json(mockMvc.perform(get("/api/settings")
                    .header("Authorization", "Bearer " + human)).andReturn());
            assertThat(defaults.get("tokenTtlSeconds").asInt()).isEqualTo(900);
            assertThat(defaults.get("approvalTtlSeconds").asInt()).isEqualTo(300);
            assertThat(defaults.has("auditExportSecret")).isFalse();

            assertThat(mockMvc.perform(get("/api/settings")
                            .header("Authorization", "Bearer " + memberToken)).andReturn().getResponse().getStatus())
                    .isEqualTo(403);
            assertThat(mockMvc.perform(put("/api/settings")
                            .header("Authorization", "Bearer " + memberToken)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"tokenTtlSeconds\":120}"))
                    .andReturn().getResponse().getStatus()).isEqualTo(403);

            MvcResult invalid = mockMvc.perform(put("/api/settings")
                            .header("Authorization", "Bearer " + human)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"tokenTtlSeconds\":5,\"auditExportUrl\":\"http://evil.example/hook\"}"))
                    .andReturn();
            assertThat(invalid.getResponse().getStatus()).isEqualTo(400);
            assertThat(json(invalid).get("error").asText()).isEqualTo("invalid_settings");

            MvcResult updated = mockMvc.perform(put("/api/settings")
                            .header("Authorization", "Bearer " + human)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of(
                                    "tokenTtlSeconds", 120,
                                    "approvalTtlSeconds", 90,
                                    "delegationMaxDepth", 2,
                                    "auditExportUrl", "https://siem.example/audit",
                                    "auditExportSecret", "siem-shared-secret"))))
                    .andReturn();
            assertThat(updated.getResponse().getStatus()).isEqualTo(200);
            JsonNode view = json(updated);
            assertThat(view.get("tokenTtlSeconds").asInt()).isEqualTo(120);
            assertThat(view.get("auditExportSecretConfigured").asBoolean()).isTrue();
            assertThat(view.has("auditExportSecret")).isFalse();
            assertThat(view.toString()).doesNotContain("siem-shared-secret");

            // Runtime consumers pick up the dashboard values immediately.
            String agentId = json(mockMvc.perform(get("/api/workspaces/" + ws + "/agents")
                    .header("Authorization", "Bearer " + human)).andReturn()).get(0).get("id").asText();
            JsonNode rotated = json(mockMvc.perform(
                    post("/api/workspaces/" + ws + "/agents/" + agentId + "/rotate-secret")
                            .header("Authorization", "Bearer " + human)).andReturn());
            JsonNode exchange = json(mockMvc.perform(post("/api/v1/tokens")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of(
                                    "clientId", rotated.get("agent").get("clientId").asText(),
                                    "clientSecret", rotated.get("clientSecret").asText(),
                                    "intent", "Check order 1042"))))
                    .andReturn());
            assertThat(exchange.get("expiresIn").asInt()).isEqualTo(120);
        } finally {
            settings.resetToEnvironment();
        }
    }
}
