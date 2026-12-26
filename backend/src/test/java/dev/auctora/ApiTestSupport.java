package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Shared harness for integration tests. Every test signs up its own user, which provisions an
 * isolated workspace, so tests do not depend on execution order or share tenant state.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class ApiTestSupport {

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected ObjectMapper json;

    protected record Res(int status, JsonNode body, String raw) {
        String text(String field) {
            return body.path(field).asText();
        }

        String text(String field, String nested) {
            return body.path(field).path(nested).asText();
        }
    }

    protected record Tenant(String token, String workspaceId, String email, String userId) {
    }

    protected record AgentCredentials(String agentId, String clientId, String clientSecret) {
    }

    protected Res call(HttpMethod method, String path, Object body, String token) {
        try {
            MockHttpServletRequestBuilder builder = MockMvcRequestBuilders.request(method, path)
                    .accept(MediaType.APPLICATION_JSON);
            if (token != null) {
                builder.header("Authorization", "Bearer " + token);
            }
            if (body != null) {
                builder.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
            }
            MockHttpServletResponse response = mvc.perform(builder).andReturn().getResponse();
            String raw = response.getContentAsString(StandardCharsets.UTF_8);
            JsonNode node;
            if (raw == null || raw.isBlank()) {
                node = json.nullNode();
            } else {
                try {
                    node = json.readTree(raw);
                } catch (Exception notJson) {
                    node = json.getNodeFactory().textNode(raw);
                }
            }
            return new Res(response.getStatus(), node, raw);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    protected Res get(String path, String token) {
        return call(HttpMethod.GET, path, null, token);
    }

    /** GET with an explicit Accept header, for endpoints that produce a non-JSON media type. */
    protected Res getAccept(String path, String accept, String token) {
        try {
            MockHttpServletRequestBuilder builder = MockMvcRequestBuilders.get(path).accept(accept);
            if (token != null) {
                builder.header("Authorization", "Bearer " + token);
            }
            MockHttpServletResponse response = mvc.perform(builder).andReturn().getResponse();
            String raw = response.getContentAsString(StandardCharsets.UTF_8);
            JsonNode node;
            try {
                node = json.readTree(raw);
            } catch (Exception notJson) {
                node = json.getNodeFactory().textNode(raw == null ? "" : raw);
            }
            return new Res(response.getStatus(), node, raw);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    protected Res post(String path, Object body, String token) {
        return call(HttpMethod.POST, path, body, token);
    }

    protected Res put(String path, Object body, String token) {
        return call(HttpMethod.PUT, path, body, token);
    }

    protected Res patch(String path, Object body, String token) {
        return call(HttpMethod.PATCH, path, body, token);
    }

    protected Res delete(String path, String token) {
        return call(HttpMethod.DELETE, path, null, token);
    }

    protected static Map<String, Object> map(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            out.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return out;
    }

    protected static List<String> tools(String... names) {
        return List.of(names);
    }

    /** Signs up a blank workspace with no demo agent, tools, credential, policy or SaaS records. */
    protected Tenant signupBlank() {
        String email = "test-" + UUID.randomUUID().toString().substring(0, 10) + "@example.com";
        Res res = post("/api/auth/signup",
                map("name", "Test User", "email", email, "password", "correct-horse-42"), null);
        assertThat(res.status()).as("signup: %s", res.raw()).isEqualTo(200);
        return new Tenant(res.text("token"), res.text("activeWorkspaceId"), email,
                res.body().path("user").path("id").asText());
    }

    protected Tenant signup() {
        Tenant tenant = signupBlank();
        seedDemo(tenant);
        return tenant;
    }

    /** Restores the optional demo template (tools, agent, policy, credential, records) for tests. */
    protected void seedDemo(Tenant tenant) {
        Res seeded = post("/api/workspaces/" + tenant.workspaceId() + "/demo/reset", null, tenant.token());
        assertThat(seeded.status()).as("seed demo: %s", seeded.raw()).isEqualTo(200);
    }

    protected AgentCredentials rotateAgentSecret(Tenant tenant) {
        Res agents = get("/api/workspaces/" + tenant.workspaceId() + "/agents", tenant.token());
        assertThat(agents.status()).isEqualTo(200);
        String agentId = agents.body().get(0).path("id").asText();
        Res rotated = post("/api/workspaces/" + tenant.workspaceId() + "/agents/" + agentId + "/rotate-secret",
                null, tenant.token());
        assertThat(rotated.status()).as("rotate: %s", rotated.raw()).isEqualTo(200);
        return new AgentCredentials(agentId, rotated.body().path("agent").path("clientId").asText(),
                rotated.text("clientSecret"));
    }

    /** Exchanges agent credentials for a short-lived token bound to the given human intent. */
    protected String agentToken(AgentCredentials credentials, String intent) {
        Res exchange = post("/api/v1/tokens",
                map("clientId", credentials.clientId(), "clientSecret", credentials.clientSecret(), "intent", intent),
                null);
        assertThat(exchange.status()).as("token exchange: %s", exchange.raw()).isEqualTo(200);
        assertThat(exchange.text("accessToken")).isNotBlank();
        return exchange.text("accessToken");
    }

    protected Res gateway(String token, String tool, Map<String, Object> arguments) {
        return post("/gateway/v1/actions", map("tool", tool, "arguments", arguments), token);
    }

    protected Map<String, Object> refundArgs(Object amount) {
        return map("orderId", "1042", "amount", amount, "reason", "Damaged accessory kit");
    }

    protected Res mcp(String token, Object payload) {
        return post("/gateway/mcp", payload, token);
    }
}
