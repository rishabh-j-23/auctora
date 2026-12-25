package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TeamRbacIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("bootstrapJdbcClient")
    private org.springframework.jdbc.core.simple.JdbcClient bootstrap;

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    private JsonNode signup(String email) throws Exception {
        return json(mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "name", "User", "email", email, "password", "correct-horse-42"))))
                .andReturn());
    }

    @Test
    void ownerAdminMemberRolesControlTeamAndGlobalSettings() throws Exception {
        JsonNode owner = signup("team-owner-" + UUID.randomUUID() + "@example.com");
        JsonNode other = signup("team-other-" + UUID.randomUUID() + "@example.com");
        String ws = owner.get("activeWorkspaceId").asText();
        String ownerToken = owner.get("token").asText();
        String otherToken = other.get("token").asText();
        String otherUserId = other.get("user").get("id").asText();
        String otherEmail = other.get("user").get("email").asText();
        String team = "/api/workspaces/" + ws + "/team";
        // Ensure the test's owner is the global OWNER regardless of JUnit ordering.
        bootstrap.sql("UPDATE memberships SET role = 'OWNER' WHERE workspace_id = :ws AND user_id = :user")
                .param("ws", ws).param("user", owner.get("user").get("id").asText()).update();

        JsonNode initial = json(mockMvc.perform(get(team).header("Authorization", "Bearer " + ownerToken)).andReturn());
        assertThat(initial.get("members")).hasSize(1);
        assertThat(initial.get("roles")).hasSize(3);
        assertThat(initial.get("roles").get(0).get("name").asText()).isEqualTo("OWNER");

        // OWNER adds an existing user as team ADMIN.
        MvcResult added = mockMvc.perform(post(team + "/members")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("email", otherEmail, "role", "ADMIN"))))
                .andReturn();
        assertThat(added.getResponse().getStatus()).isEqualTo(200);
        String adminToken = otherToken;

        // Team ADMIN can manage team members and workspace resources, but not global settings.
        String newEmail = "team-invited-" + UUID.randomUUID() + "@example.com";
        MvcResult invited = mockMvc.perform(post(team + "/members")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("email", newEmail, "role", "MEMBER"))))
                .andReturn();
        assertThat(invited.getResponse().getStatus()).isEqualTo(200);
        JsonNode invite = json(invited);
        String generatedPassword = invite.get("generatedPassword").asText();
        String memberId = invite.get("member").get("userId").asText();
        assertThat(generatedPassword).startsWith("auctora-invite-");

        JsonNode memberLogin = json(mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("email", newEmail, "password", generatedPassword))))
                .andReturn());
        String memberToken = memberLogin.get("token").asText();

        assertThat(mockMvc.perform(post("/api/workspaces/" + ws + "/agents")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Team Agent\"}"))
                .andReturn().getResponse().getStatus()).isEqualTo(201);
        assertThat(mockMvc.perform(get("/api/settings").header("Authorization", "Bearer " + adminToken))
                .andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mockMvc.perform(post(team + "/members")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("email", "x@example.com", "role", "OWNER"))))
                .andReturn().getResponse().getStatus()).isEqualTo(403);

        // MEMBER can read but cannot mutate.
        assertThat(mockMvc.perform(get("/api/workspaces/" + ws + "/overview")
                        .header("Authorization", "Bearer " + memberToken)).andReturn().getResponse().getStatus())
                .isEqualTo(200);
        assertThat(mockMvc.perform(post("/api/workspaces/" + ws + "/agents")
                        .header("Authorization", "Bearer " + memberToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Rogue\"}"))
                .andReturn().getResponse().getStatus()).isEqualTo(403);

        // Cannot demote the last OWNER; ADMIN can be promoted by OWNER and removed.
        assertThat(mockMvc.perform(patch(team + "/members/" + owner.get("user").get("id").asText())
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ADMIN\"}"))
                .andReturn().getResponse().getStatus()).isEqualTo(409);
        assertThat(mockMvc.perform(patch(team + "/members/" + memberId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ADMIN\"}"))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(mockMvc.perform(delete(team + "/members/" + otherUserId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(json(mockMvc.perform(get(team).header("Authorization", "Bearer " + ownerToken)).andReturn())
                .get("members")).hasSize(2);
    }
}
