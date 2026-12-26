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

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PolicyCopilotIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper mapper;

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void draftsValidatedPolicyWithDryRunAndNeverPublishes() throws Exception {
        String signup = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Copilot Tester\",\"email\":\"copilot-"
                                + UUID.randomUUID() + "@example.com\",\"password\":\"correct-horse-42\"}"))
                .andReturn().getResponse().getContentAsString();
        String token = mapper.readTree(signup).get("token").asText();
        String ws = mapper.readTree(signup).get("activeWorkspaceId").asText();
        mockMvc.perform(post("/api/workspaces/" + ws + "/demo/reset")
                        .header("Authorization", "Bearer " + token))
                .andReturn();

        String auditBefore = mockMvc.perform(get("/api/workspaces/" + ws + "/audit?limit=300")
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getContentAsString();
        String description = "Allow read lookups and small refunds up to $80, ask for larger ones, deny over $400";
        MvcResult result = mockMvc.perform(post("/api/workspaces/" + ws + "/policy/copilot")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(java.util.Map.of("description", description))))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode suggestion = json(result);
        assertThat(suggestion.get("engine").asText()).isEqualTo("heuristic");
        assertThat(suggestion.get("draft").get("rules").size()).isGreaterThanOrEqualTo(2);
        assertThat(suggestion.get("dryRun").size()).isGreaterThanOrEqualTo(4);
        assertThat(suggestion.get("notes").toString()).contains("Draft only");

        java.util.Set<String> effects = new java.util.HashSet<>();
        suggestion.get("dryRun").forEach(sample -> effects.add(sample.get("effect").asText()));
        assertThat(effects).contains("ALLOW", "ASK", "DENY");

        // Copilot must not mutate the active policy or audit log.
        assertThat(json(mockMvc.perform(get("/api/workspaces/" + ws + "/policy")
                        .header("Authorization", "Bearer " + token)).andReturn()).get("version").asInt())
                .isEqualTo(1);
        assertThat(mockMvc.perform(get("/api/workspaces/" + ws + "/audit?limit=300")
                        .header("Authorization", "Bearer " + token)).andReturn().getResponse().getContentAsString())
                .isEqualTo(auditBefore);

        // A human can deliberately publish the reviewed draft.
        JsonNode draft = suggestion.get("draft");
        MvcResult published = mockMvc.perform(put("/api/workspaces/" + ws + "/policy")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(java.util.Map.of(
                                "name", draft.get("name").asText(),
                                "requireIntentCheck", draft.get("requireIntentCheck").asBoolean(),
                                "maxActionsPerDay", draft.get("maxActionsPerDay").asInt(),
                                "maxDailyAmount", draft.get("maxDailyAmount").asDouble(),
                                "rules", draft.get("rules")))))
                .andReturn();
        assertThat(published.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(published).get("version").asInt()).isEqualTo(2);

        MvcResult blank = mockMvc.perform(post("/api/workspaces/" + ws + "/policy/copilot")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"   \"}"))
                .andReturn();
        assertThat(blank.getResponse().getStatus()).isEqualTo(400);
    }
}
