package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.ThumbprintUtils;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import dev.auctora.service.DpopService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "auctora.dpop-enabled=true")
class DpopIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private org.springframework.jdbc.core.simple.JdbcClient jdbc;

    @org.junit.jupiter.api.BeforeEach
    void clearSettingsOverrides() {
        jdbc.sql("DELETE FROM instance_settings").update();
    }

    @Autowired
    private ObjectMapper mapper;

    private String proof(ECKey key, String method, String htu, String accessToken) throws Exception {
        JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.ES256)
                .type(new JOSEObjectType("dpop+jwt"))
                .jwk(key.toPublicJWK())
                .build();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issueTime(Date.from(Instant.now()))
                .jwtID(UUID.randomUUID().toString())
                .claim("htm", method)
                .claim("htu", htu);
        if (accessToken != null) {
            claims.claim("ath", DpopService.accessTokenHash(accessToken));
        }
        SignedJWT jwt = new SignedJWT(header, claims.build());
        jwt.sign(new ECDSASigner(key));
        return jwt.serialize();
    }

    @Test
    void bindsAgentTokensToDpopKeyAndEnforcesProofsOnGateway() throws Exception {
        ECKey key = new ECKeyGenerator(Curve.P_256).generate();
        String expectedJkt = ThumbprintUtils.compute(key.toPublicJWK()).toString();
        String tokenUrl = "http://localhost/api/v1/tokens";
        String gatewayUrl = "http://localhost/gateway/v1/actions";

        String signup = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"DPoP Tester\",\"email\":\"dpop-"
                                + UUID.randomUUID() + "@example.com\",\"password\":\"correct-horse-42\"}"))
                .andReturn().getResponse().getContentAsString();
        JsonNode signupJson = mapper.readTree(signup);
        String humanToken = signupJson.get("token").asText();
        String ws = signupJson.get("activeWorkspaceId").asText();
        mockMvc.perform(post("/api/workspaces/" + ws + "/demo/reset")
                        .header("Authorization", "Bearer " + humanToken))
                .andReturn();
        String agentId = mapper.readTree(mockMvc.perform(get("/api/workspaces/" + ws + "/agents")
                        .header("Authorization", "Bearer " + humanToken))
                .andReturn().getResponse().getContentAsString()).get(0).get("id").asText();
        JsonNode rotated = mapper.readTree(mockMvc.perform(
                        post("/api/workspaces/" + ws + "/agents/" + agentId + "/rotate-secret")
                                .header("Authorization", "Bearer " + humanToken))
                .andReturn().getResponse().getContentAsString());
        String body = mapper.writeValueAsString(Map.of(
                "clientId", rotated.get("agent").get("clientId").asText(),
                "clientSecret", rotated.get("clientSecret").asText(),
                "intent", "Check order 1042"));

        MvcResult missing = mockMvc.perform(post("/api/v1/tokens")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn();
        assertThat(missing.getResponse().getStatus()).isEqualTo(401);
        assertThat(missing.getResponse().getContentAsString()).contains("dpop_required");

        MvcResult wrongHtm = mockMvc.perform(post("/api/v1/tokens")
                        .header("DPoP", proof(key, "GET", tokenUrl, null))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn();
        assertThat(wrongHtm.getResponse().getStatus()).isEqualTo(401);
        assertThat(wrongHtm.getResponse().getContentAsString()).contains("invalid_dpop_proof");

        MvcResult exchanged = mockMvc.perform(post("/api/v1/tokens")
                        .header("DPoP", proof(key, "POST", tokenUrl, null))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn();
        assertThat(exchanged.getResponse().getStatus()).isEqualTo(200);
        String agentToken = mapper.readTree(exchanged.getResponse().getContentAsString()).get("accessToken").asText();
        JsonNode claims = mapper.readTree(Base64.getUrlDecoder().decode(agentToken.split("\\.")[1]));
        assertThat(claims.get("dpop_jkt").asText()).isEqualTo(expectedJkt);

        String action = "{\"tool\":\"billing.get_order\",\"arguments\":{\"orderId\":\"1042\"}}";
        MvcResult noProof = mockMvc.perform(post("/gateway/v1/actions")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON).content(action))
                .andReturn();
        assertThat(noProof.getResponse().getStatus()).isEqualTo(401);
        assertThat(noProof.getResponse().getContentAsString()).contains("dpop_required");

        String validProof = proof(key, "POST", gatewayUrl, agentToken);
        MvcResult allowed = mockMvc.perform(post("/gateway/v1/actions")
                        .header("Authorization", "Bearer " + agentToken)
                        .header("DPoP", validProof)
                        .contentType(MediaType.APPLICATION_JSON).content(action))
                .andReturn();
        assertThat(allowed.getResponse().getStatus()).isEqualTo(200);
        assertThat(allowed.getResponse().getContentAsString()).contains("ALLOW");

        MvcResult replay = mockMvc.perform(post("/gateway/v1/actions")
                        .header("Authorization", "Bearer " + agentToken)
                        .header("DPoP", validProof)
                        .contentType(MediaType.APPLICATION_JSON).content(action))
                .andReturn();
        assertThat(replay.getResponse().getStatus()).isEqualTo(401);
        assertThat(replay.getResponse().getContentAsString()).contains("replay");

        ECKey otherKey = new ECKeyGenerator(Curve.P_256).generate();
        MvcResult wrongKey = mockMvc.perform(post("/gateway/v1/actions")
                        .header("Authorization", "Bearer " + agentToken)
                        .header("DPoP", proof(otherKey, "POST", gatewayUrl, agentToken))
                        .contentType(MediaType.APPLICATION_JSON).content(action))
                .andReturn();
        assertThat(wrongKey.getResponse().getStatus()).isEqualTo(401);
        assertThat(wrongKey.getResponse().getContentAsString()).contains("invalid_dpop_proof");

        MvcResult wrongAth = mockMvc.perform(post("/gateway/mcp")
                        .header("Authorization", "Bearer " + agentToken)
                        .header("DPoP", proof(key, "POST", "http://localhost/gateway/mcp", "some-other-token"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}"))
                .andReturn();
        assertThat(wrongAth.getResponse().getStatus()).isEqualTo(401);
        assertThat(wrongAth.getResponse().getContentAsString()).contains("-32001");
    }
}
