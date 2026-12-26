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

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PolicyShadowIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper mapper;

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void shadowDecisionsAreAuditedWithoutChangingEnforcement() throws Exception {
        String signup = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Shadow Tester\",\"email\":\"shadow-"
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
                                "intent", "Refund $40 for order 1042"))))
                .andReturn()).get("accessToken").asText();

        List<Map<String, Object>> shadowRules = List.of(
                Map.of("id", "s-read", "name", "Read lookups", "effect", "ALLOW",
                        "tools", List.of("billing.get_order"), "conditions", List.of()),
                Map.of("id", "s-deny-refund", "name", "Block all refunds", "effect", "DENY",
                        "tools", List.of("billing.issue_refund"), "conditions", List.of()));

        MvcResult configured = mockMvc.perform(put("/api/workspaces/" + ws + "/policy/shadow")
                        .header("Authorization", "Bearer " + human)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "name", "No-refunds experiment", "requireIntentCheck", true,
                                "maxActionsPerDay", 500, "maxDailyAmount", 1000, "rules", shadowRules))))
                .andReturn();
        assertThat(configured.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(configured).get("name").asText()).isEqualTo("No-refunds experiment");

        MvcResult shadowGet = mockMvc.perform(get("/api/workspaces/" + ws + "/policy/shadow")
                        .header("Authorization", "Bearer " + human)).andReturn();
        assertThat(json(shadowGet).get("rules").size()).isEqualTo(2);

        // Active policy allows $40; shadow would deny it. Enforcement must stay ALLOW.
        String refund = "{\"tool\":\"billing.issue_refund\",\"arguments\":{\"orderId\":\"1042\",\"amount\":40,\"reason\":\"shadow test\"}}";
        assertThat(mockMvc.perform(post("/gateway/v1/actions")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON).content(refund))
                .andReturn().getResponse().getStatus()).isEqualTo(200);

        String lookup = "{\"tool\":\"billing.get_order\",\"arguments\":{\"orderId\":\"1042\"}}";
        assertThat(mockMvc.perform(post("/gateway/v1/actions")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON).content(lookup))
                .andReturn().getResponse().getStatus()).isEqualTo(200);

        JsonNode audit = json(mockMvc.perform(get("/api/workspaces/" + ws + "/audit?limit=300")
                .header("Authorization", "Bearer " + human)).andReturn());
        var decisions = mapper.createArrayNode();
        audit.forEach(e -> {
            if ("policy.shadow_decided".equals(e.get("type").asText())) decisions.add(e.get("payload"));
        });
        assertThat(decisions.size()).isEqualTo(2);
        JsonNode refundDecision = null;
        for (JsonNode d : decisions) {
            if ("billing.issue_refund".equals(d.get("tool").asText())) refundDecision = d;
        }
        assertThat(refundDecision).isNotNull();
        assertThat(refundDecision.get("activeEffect").asText()).isEqualTo("ALLOW");
        assertThat(refundDecision.get("shadowEffect").asText()).isEqualTo("DENY");
        assertThat(refundDecision.get("agreement").asBoolean()).isFalse();

        // Clearing shadow mode stops shadow audit events while leaving enforcement unchanged.
        assertThat(mockMvc.perform(delete("/api/workspaces/" + ws + "/policy/shadow")
                        .header("Authorization", "Bearer " + human)).andReturn().getResponse().getStatus())
                .isEqualTo(200);
        assertThat(mockMvc.perform(get("/api/workspaces/" + ws + "/policy/shadow")
                        .header("Authorization", "Bearer " + human)).andReturn().getResponse().getContentAsString())
                .isEqualTo("null");
        assertThat(mockMvc.perform(post("/gateway/v1/actions")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON).content(refund))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        JsonNode after = json(mockMvc.perform(get("/api/workspaces/" + ws + "/audit?limit=300")
                .header("Authorization", "Bearer " + human)).andReturn());
        long shadowCount = 0;
        for (JsonNode e : after) if ("policy.shadow_decided".equals(e.get("type").asText())) shadowCount++;
        assertThat(shadowCount).isEqualTo(2);
        assertThat(json(mockMvc.perform(post("/api/workspaces/" + ws + "/audit/verify")
                .header("Authorization", "Bearer " + human)).andReturn()).get("valid").asBoolean()).isTrue();
    }
}
