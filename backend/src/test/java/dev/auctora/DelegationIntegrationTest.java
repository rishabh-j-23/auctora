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

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DelegationIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper mapper;

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    private JsonNode postJson(String path, String token, String body) throws Exception {
        var builder = post(path).contentType(MediaType.APPLICATION_JSON).content(body);
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return json(mockMvc.perform(builder).andReturn());
    }

    private String signup() throws Exception {
        JsonNode signup = postJson("/api/auth/signup", null, "{\"name\":\"Delegation Tester\",\"email\":\"del-"
                + UUID.randomUUID() + "@example.com\",\"password\":\"correct-horse-42\"}");
        String token = signup.get("token").asText();
        String ws = signup.get("activeWorkspaceId").asText();
        postJson("/api/workspaces/" + ws + "/demo/reset", token, "{}");
        return token;
    }

    private String rootToken(String human, String ws) throws Exception {
        JsonNode agents = json(mockMvc.perform(get("/api/workspaces/" + ws + "/agents")
                .header("Authorization", "Bearer " + human)).andReturn());
        String parentId = agents.get(0).get("id").asText();
        JsonNode rotated = postJson("/api/workspaces/" + ws + "/agents/" + parentId + "/rotate-secret", human, "{}");
        return postJson("/api/v1/tokens", null, mapper.writeValueAsString(java.util.Map.of(
                "clientId", rotated.get("agent").get("clientId").asText(),
                "clientSecret", rotated.get("clientSecret").asText(),
                "intent", "Check order 1042"))).get("accessToken").asText();
    }

    @Test
    void delegatesScopeAndCascadesRevocation() throws Exception {
        String humanA = signup();
        String humanB = signup();
        String wsA = json(mockMvc.perform(get("/api/me").header("Authorization", "Bearer " + humanA))
                .andReturn()).get("workspaces").get(0).get("id").asText();
        String wsB = json(mockMvc.perform(get("/api/me").header("Authorization", "Bearer " + humanB))
                .andReturn()).get("workspaces").get(0).get("id").asText();

        JsonNode parent = json(mockMvc.perform(get("/api/workspaces/" + wsA + "/agents")
                .header("Authorization", "Bearer " + humanA)).andReturn()).get(0);
        JsonNode childAgent = postJson("/api/workspaces/" + wsA + "/agents", humanA,
                "{\"name\":\"Sub-agent\",\"description\":\"Delegated worker\"}");
        String childAgentId = childAgent.get("agent").get("id").asText();

        String root = rootToken(humanA, wsA);
        JsonNode rootClaims = mapper.readTree(java.util.Base64.getUrlDecoder().decode(root.split("\\.")[1]));

        String action = "{\"tool\":\"billing.get_order\",\"arguments\":{\"orderId\":\"1042\"}}";
        // Self-delegation and cross-tenant delegation are rejected.
        MvcResult self = mockMvc.perform(post("/gateway/v1/delegate")
                        .header("Authorization", "Bearer " + root)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(java.util.Map.of(
                                "childAgentId", parent.get("id").asText(), "intent", "self"))))
                .andReturn();
        assertThat(self.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(self).get("error").asText()).isEqualTo("invalid_delegation");

        MvcResult foreign = mockMvc.perform(post("/gateway/v1/delegate")
                        .header("Authorization", "Bearer " + root)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(java.util.Map.of(
                                "childAgentId", "foreign-agent", "intent", "cross-tenant"))))
                .andReturn();
        assertThat(foreign.getResponse().getStatus()).isEqualTo(404);

        MvcResult delegated = mockMvc.perform(post("/gateway/v1/delegate")
                        .header("Authorization", "Bearer " + root)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(java.util.Map.of(
                                "childAgentId", childAgentId, "intent", "Check order 1042"))))
                .andReturn();
        assertThat(delegated.getResponse().getStatus()).isEqualTo(200);
        JsonNode child = json(delegated);
        assertThat(child.get("depth").asInt()).isEqualTo(2);
        assertThat(child.get("parentJti").asText()).isEqualTo(rootClaims.get("jti").asText());
        assertThat(child.get("familyId").asText()).isEqualTo(rootClaims.get("family_id").asText());
        String childToken = child.get("accessToken").asText();

        MvcResult childAction = mockMvc.perform(post("/gateway/v1/actions")
                        .header("Authorization", "Bearer " + childToken)
                        .contentType(MediaType.APPLICATION_JSON).content(action))
                .andReturn();
        assertThat(childAction.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(childAction).get("decision").asText()).isEqualTo("ALLOW");

        // Two levels of delegation are allowed; a fourth level exceeds the default max depth of 3.
        String secondChildAgentId = postJson("/api/workspaces/" + wsA + "/agents", humanA,
                "{\"name\":\"Sub-sub-agent\",\"description\":\"Nested worker\"}")
                .get("agent").get("id").asText();
        MvcResult grandchildRes = mockMvc.perform(post("/gateway/v1/delegate")
                        .header("Authorization", "Bearer " + childToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(java.util.Map.of(
                                "childAgentId", secondChildAgentId, "intent", "Check order 1042"))))
                .andReturn();
        assertThat(grandchildRes.getResponse().getStatus()).isEqualTo(200);
        String grandchildToken = json(grandchildRes).get("accessToken").asText();
        MvcResult tooDeep = mockMvc.perform(post("/gateway/v1/delegate")
                        .header("Authorization", "Bearer " + grandchildToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(java.util.Map.of(
                                "childAgentId", childAgentId, "intent", "too deep"))))
                .andReturn();
        assertThat(tooDeep.getResponse().getStatus()).isEqualTo(403);
        assertThat(json(tooDeep).get("error").asText()).isEqualTo("delegation_depth_exceeded");

        // Explicitly revoking the child subtree leaves the root token working.
        MvcResult revoke = mockMvc.perform(post("/gateway/v1/tokens/revoke")
                        .header("Authorization", "Bearer " + root)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(java.util.Map.of("jti", child.get("jti").asText()))))
                .andReturn();
        assertThat(revoke.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(revoke).get("revoked").asInt()).isEqualTo(2);
        MvcResult revokedChild = mockMvc.perform(post("/gateway/v1/actions")
                        .header("Authorization", "Bearer " + childToken)
                        .contentType(MediaType.APPLICATION_JSON).content(action))
                .andReturn();
        assertThat(revokedChild.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(revokedChild).get("error").asText()).isEqualTo("token_revoked");
        MvcResult revokedGrandchild = mockMvc.perform(post("/gateway/v1/actions")
                        .header("Authorization", "Bearer " + grandchildToken)
                        .contentType(MediaType.APPLICATION_JSON).content(action))
                .andReturn();
        assertThat(revokedGrandchild.getResponse().getStatus()).isEqualTo(401);
        assertThat(mockMvc.perform(post("/gateway/v1/actions")
                        .header("Authorization", "Bearer " + root)
                        .contentType(MediaType.APPLICATION_JSON).content(action))
                .andReturn().getResponse().getStatus()).isEqualTo(200);

        // Disabling the parent agent cascades revocation to all descendants in its token families.
        MvcResult freshChild = mockMvc.perform(post("/gateway/v1/delegate")
                        .header("Authorization", "Bearer " + root)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(java.util.Map.of(
                                "childAgentId", childAgentId, "intent", "Check order 1042"))))
                .andReturn();
        assertThat(freshChild.getResponse().getStatus()).isEqualTo(200);
        String freshChildToken = json(freshChild).get("accessToken").asText();
        assertThat(postJson("/api/workspaces/" + wsA + "/agents/" + parent.get("id").asText() + "/disable",
                humanA, "{}").get("status").asText()).isEqualTo("DISABLED");

        MvcResult cascade = mockMvc.perform(post("/gateway/v1/actions")
                        .header("Authorization", "Bearer " + freshChildToken)
                        .contentType(MediaType.APPLICATION_JSON).content(action))
                .andReturn();
        assertThat(cascade.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(cascade).get("error").asText()).isEqualTo("token_revoked");
        assertThat(json(mockMvc.perform(post("/api/workspaces/" + wsA + "/audit/verify")
                .header("Authorization", "Bearer " + humanA)).andReturn()).get("valid").asBoolean()).isTrue();
        assertThat(wsB).isNotBlank();
    }
}
