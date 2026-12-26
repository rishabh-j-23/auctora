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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DemoDataDeletionIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper mapper;

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void demoDataCanBeDeletedAndRestoredWithoutHardcoding() throws Exception {
        String signup = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Demo Cleanup\",\"email\":\"demo-delete-"
                                + UUID.randomUUID() + "@example.com\",\"password\":\"correct-horse-42\"}"))
                .andReturn().getResponse().getContentAsString();
        String human = mapper.readTree(signup).get("token").asText();
        String ws = mapper.readTree(signup).get("activeWorkspaceId").asText();
        mockMvc.perform(post("/api/workspaces/" + ws + "/demo/reset")
                        .header("Authorization", "Bearer " + human))
                .andReturn();
        String agentId = json(mockMvc.perform(get("/api/workspaces/" + ws + "/agents")
                .header("Authorization", "Bearer " + human)).andReturn()).get(0).get("id").asText();
        JsonNode rotated = json(mockMvc.perform(
                post("/api/workspaces/" + ws + "/agents/" + agentId + "/rotate-secret")
                        .header("Authorization", "Bearer " + human)).andReturn());
        String agentToken = json(mockMvc.perform(post("/api/v1/tokens")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "clientId", rotated.get("agent").get("clientId").asText(),
                                "clientSecret", rotated.get("clientSecret").asText(),
                                "intent", "Check order 1042"))))
                .andReturn()).get("accessToken").asText();

        JsonNode before = json(mockMvc.perform(get("/api/workspaces/" + ws + "/demo")
                .header("Authorization", "Bearer " + human)).andReturn());
        assertThat(before.get("demoDataPresent").asBoolean()).isTrue();
        assertThat(before.get("seededCredentialPresent").asBoolean()).isTrue();

        MvcResult deleted = mockMvc.perform(delete("/api/workspaces/" + ws + "/demo")
                        .header("Authorization", "Bearer " + human))
                .andReturn();
        assertThat(deleted.getResponse().getStatus()).isEqualTo(200);
        JsonNode after = json(mockMvc.perform(get("/api/workspaces/" + ws + "/demo")
                .header("Authorization", "Bearer " + human)).andReturn());
        assertThat(after.get("demoDataPresent").asBoolean()).isFalse();
        assertThat(after.get("seededCredentialPresent").asBoolean()).isFalse();
        assertThat(json(mockMvc.perform(get("/api/workspaces/" + ws + "/credentials")
                .header("Authorization", "Bearer " + human)).andReturn())).isEmpty();

        // Reading a tool does not re-seed deleted demo data.
        JsonNode lookup = json(mockMvc.perform(post("/gateway/v1/actions")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tool\":\"billing.get_order\",\"arguments\":{\"orderId\":\"1042\"}}"))
                .andReturn());
        assertThat(lookup.get("result").get("found").asBoolean()).isFalse();
        assertThat(json(mockMvc.perform(get("/api/workspaces/" + ws + "/audit?limit=300")
                .header("Authorization", "Bearer " + human)).andReturn()).toString()).contains("demo.deleted");

        // Reset restores both demo records and the seeded credential.
        assertThat(mockMvc.perform(post("/api/workspaces/" + ws + "/demo/reset")
                        .header("Authorization", "Bearer " + human)).andReturn().getResponse().getStatus())
                .isEqualTo(200);
        JsonNode restored = json(mockMvc.perform(get("/api/workspaces/" + ws + "/demo")
                .header("Authorization", "Bearer " + human)).andReturn());
        assertThat(restored.get("demoDataPresent").asBoolean()).isTrue();
        assertThat(restored.get("seededCredentialPresent").asBoolean()).isTrue();
        assertThat(json(mockMvc.perform(post("/api/workspaces/" + ws + "/audit/verify")
                .header("Authorization", "Bearer " + human)).andReturn()).get("valid").asBoolean()).isTrue();
    }
}
