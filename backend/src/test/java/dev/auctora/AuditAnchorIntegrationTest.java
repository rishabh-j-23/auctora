package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.service.AuditAnchorService;
import dev.auctora.service.AuditService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuditAnchorIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private AuditService auditService;

    private String signup() throws Exception {
        String res = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Anchor Tester\",\"email\":\"anchor-"
                                + UUID.randomUUID() + "@example.com\",\"password\":\"correct-horse-42\"}"))
                .andReturn().getResponse().getContentAsString();
        String token = mapper.readTree(res).get("token").asText();
        String ws = mapper.readTree(res).get("activeWorkspaceId").asText();
        mockMvc.perform(post("/api/workspaces/" + ws + "/demo/reset")
                        .header("Authorization", "Bearer " + token))
                .andReturn();
        return token;
    }

    @Test
    void signedAnchorVerifiesAgainstCurrentChainAndDetectsChanges() throws Exception {
        String token = signup();
        JsonNode me = mapper.readTree(mockMvc.perform(get("/api/me")
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getContentAsString());
        String ws = me.get("workspaces").get(0).get("id").asText();

        String anchorJson = mockMvc.perform(get("/api/workspaces/" + ws + "/audit/anchor")
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getContentAsString();
        AuditAnchorService.Anchor anchor = mapper.readValue(anchorJson, AuditAnchorService.Anchor.class);
        assertThat(anchor.algorithm()).isEqualTo("HMAC-SHA256");
        assertThat(anchor.signature()).isNotBlank();
        assertThat(anchor.sequence()).isGreaterThan(0);
        assertThat(anchor.headHash()).hasSize(64);

        String submission = mapper.writeValueAsString(new AuditAnchorService.AnchorSubmission(
                anchor.sequence(), anchor.headHash(), anchor.signedAt(), anchor.signature()));
        JsonNode verified = mapper.readTree(mockMvc.perform(post("/api/workspaces/" + ws + "/audit/anchor/verify")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submission))
                .andReturn().getResponse().getContentAsString());
        assertThat(verified.get("valid").asBoolean()).isTrue();
        assertThat(verified.get("signatureValid").asBoolean()).isTrue();
        assertThat(verified.get("matchesCurrentHead").asBoolean()).isTrue();

        String tampered = mapper.writeValueAsString(new AuditAnchorService.AnchorSubmission(
                anchor.sequence(), anchor.headHash(), anchor.signedAt(), "invalid-signature"));
        JsonNode badSig = mapper.readTree(mockMvc.perform(post("/api/workspaces/" + ws + "/audit/anchor/verify")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(tampered))
                .andReturn().getResponse().getContentAsString());
        assertThat(badSig.get("valid").asBoolean()).isFalse();
        assertThat(badSig.get("signatureValid").asBoolean()).isFalse();

        // A new event changes the chain head; the old anchor's signature stays valid but no longer matches.
        auditService.log(ws, "test.anchor_marker", java.util.Map.of("note", "after anchor"));
        JsonNode stale = mapper.readTree(mockMvc.perform(post("/api/workspaces/" + ws + "/audit/anchor/verify")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submission))
                .andReturn().getResponse().getContentAsString());
        assertThat(stale.get("signatureValid").asBoolean()).isTrue();
        assertThat(stale.get("matchesCurrentHead").asBoolean()).isFalse();
        assertThat(stale.get("valid").asBoolean()).isFalse();
    }

    @Test
    void anchorIsPrivateToItsWorkspace() throws Exception {
        String tokenA = signup();
        String tokenB = signup();
        String wsA = mapper.readTree(mockMvc.perform(get("/api/me")
                        .header("Authorization", "Bearer " + tokenA))
                .andReturn().getResponse().getContentAsString())
                .get("workspaces").get(0).get("id").asText();

        int status = mockMvc.perform(get("/api/workspaces/" + wsA + "/audit/anchor")
                        .header("Authorization", "Bearer " + tokenB))
                .andReturn().getResponse().getStatus();
        assertThat(status).isEqualTo(404);
    }
}
