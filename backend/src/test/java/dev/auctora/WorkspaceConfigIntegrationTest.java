package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;

class WorkspaceConfigIntegrationTest extends ApiTestSupport {

    @Autowired
    JdbcClient jdbc;

    @Test
    void credentialsAreWriteOnlyEncryptedAtRestAndProtectedWhenMapped() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        String secretValue = "carrier_live_9f8e7d6c5b4a3210";

        Res created = post("/api/workspaces/" + ws + "/credentials",
                map("name", "Carrier API", "kind", "BEARER", "value", secretValue), tenant.token());
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.text("name")).isEqualTo("Carrier API");
        assertThat(created.text("kind")).isEqualTo("BEARER");
        assertThat(created.text("hint")).contains("••••");
        assertThat(created.raw()).doesNotContain(secretValue);
        String credentialId = created.text("id");

        // The plaintext is never returned by list endpoints.
        Res list = get("/api/workspaces/" + ws + "/credentials", tenant.token());
        assertThat(list.status()).isEqualTo(200);
        assertThat(list.body()).hasSize(2);
        assertThat(list.raw()).doesNotContain(secretValue);

        // At rest only ciphertext is stored — never the plaintext.
        String ciphertext = jdbc.sql("SELECT ciphertext FROM credentials WHERE id = :id")
                .param("id", credentialId).query(String.class).single();
        assertThat(ciphertext).doesNotContain(secretValue).isNotBlank();

        // The audit log records the creation without the secret.
        Res audit = get("/api/workspaces/" + ws + "/audit?limit=100", tenant.token());
        assertThat(audit.raw()).doesNotContain(secretValue).contains("credential.created");
        JsonNode createdEvent = null;
        for (JsonNode e : audit.body()) {
            if ("credential.created".equals(e.path("type").asText())) {
                createdEvent = e;
                break;
            }
        }
        assertThat(createdEvent).isNotNull();
        assertThat(createdEvent.path("payload").path("name").asText()).isEqualTo("Carrier API");
        assertThat(createdEvent.path("payload").has("value")).isFalse();
        assertThat(createdEvent.path("payload").has("ciphertext")).isFalse();

        // Validation.
        assertThat(post("/api/workspaces/" + ws + "/credentials",
                map("name", "", "kind", "API_KEY", "value", "x"), tenant.token()).status()).isEqualTo(400);
        assertThat(post("/api/workspaces/" + ws + "/credentials",
                map("name", "Empty", "kind", "API_KEY", "value", " "), tenant.token()).status()).isEqualTo(400);

        // The seeded billing credential is mapped to billing.issue_refund and cannot be deleted.
        Res seededList = get("/api/workspaces/" + ws + "/credentials", tenant.token());
        String seededId = null;
        for (JsonNode c : seededList.body()) {
            if ("Billing API (demo)".equals(c.path("name").asText())) {
                seededId = c.path("id").asText();
            }
        }
        assertThat(seededId).isNotBlank();
        Res blocked = delete("/api/workspaces/" + ws + "/credentials/" + seededId, tenant.token());
        assertThat(blocked.status()).isEqualTo(409);
        assertThat(blocked.text("error")).isEqualTo("credential_in_use");

        // The unmapped test credential can be deleted and then disappears.
        Res deleted = delete("/api/workspaces/" + ws + "/credentials/" + credentialId, tenant.token());
        assertThat(deleted.status()).isEqualTo(204);
        assertThat(get("/api/workspaces/" + ws + "/credentials", tenant.token()).body()).hasSize(1);
        assertThat(delete("/api/workspaces/" + ws + "/credentials/" + credentialId, tenant.token()).status()).isEqualTo(404);
        // Cross-tenant delete is a 404 as well.
        Tenant other = signup();
        assertThat(delete("/api/workspaces/" + ws + "/credentials/" + seededId, other.token()).status()).isEqualTo(404);
    }

    @Test
    void toolsCanBeToggledAndTheOverviewReflectsIt() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        Res tools = get("/api/workspaces/" + ws + "/tools", tenant.token());
        assertThat(tools.status()).isEqualTo(200);
        assertThat(tools.body()).hasSize(4);
        String orderToolId = null;
        for (JsonNode t : tools.body()) {
            assertThat(t.path("enabled").asBoolean()).isTrue();
            if ("billing.get_order".equals(t.path("name").asText())) {
                orderToolId = t.path("id").asText();
            }
        }
        assertThat(orderToolId).isNotBlank();

        Res disabled = patch("/api/workspaces/" + ws + "/tools/" + orderToolId, map("enabled", false), tenant.token());
        assertThat(disabled.status()).isEqualTo(200);
        assertThat(disabled.body().path("enabled").asBoolean()).isFalse();
        assertThat(get("/api/workspaces/" + ws + "/overview", tenant.token()).body().path("toolsEnabled").asInt())
                .isEqualTo(3);

        Res badRequest = patch("/api/workspaces/" + ws + "/tools/" + orderToolId, map(), tenant.token());
        assertThat(badRequest.status()).isEqualTo(400);
        assertThat(patch("/api/workspaces/" + ws + "/tools/does-not-exist", map("enabled", true), tenant.token()).status())
                .isEqualTo(404);

        Res enabled = patch("/api/workspaces/" + ws + "/tools/" + orderToolId, map("enabled", true), tenant.token());
        assertThat(enabled.status()).isEqualTo(200);
        assertThat(enabled.body().path("enabled").asBoolean()).isTrue();
        assertThat(get("/api/workspaces/" + ws + "/overview", tenant.token()).body().path("toolsEnabled").asInt())
                .isEqualTo(4);
    }

    @Test
    void llmKeyIsValidatedEncryptedAndNeverEchoed() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        String apiKey = "sk-test-abcdefghijklmnopqrstuvwxyz0123456789";

        Res initial = get("/api/workspaces/" + ws + "/llm", tenant.token());
        assertThat(initial.status()).isEqualTo(200);
        assertThat(initial.body().path("configured").asBoolean()).isFalse();
        assertThat(initial.raw()).doesNotContain("apiKeyCiphertext");

        // Validation.
        assertThat(put("/api/workspaces/" + ws + "/llm",
                map("provider", "NOT_A_PROVIDER", "model", "gpt-4o-mini", "apiKey", apiKey), tenant.token()).status())
                .isEqualTo(400);
        assertThat(put("/api/workspaces/" + ws + "/llm",
                map("provider", "OPENAI", "model", "", "apiKey", apiKey), tenant.token()).status()).isEqualTo(400);
        assertThat(put("/api/workspaces/" + ws + "/llm",
                map("provider", "OPENAI", "model", "gpt-4o-mini"), tenant.token()).status()).isEqualTo(400);
        assertThat(put("/api/workspaces/" + ws + "/llm",
                map("provider", "OPENAI_COMPATIBLE", "model", "local-model", "apiKey", apiKey), tenant.token()).status())
                .isEqualTo(400);
        assertThat(put("/api/workspaces/" + ws + "/llm",
                map("provider", "OPENAI_COMPATIBLE", "model", "local-model", "apiKey", apiKey, "baseUrl", "ftp://bad"),
                tenant.token()).status()).isEqualTo(400);
        // Testing before a key exists is a clean client error.
        Res testMissing = post("/api/workspaces/" + ws + "/llm/test", null, tenant.token());
        assertThat(testMissing.status()).isEqualTo(400);

        // Save a valid key.
        Res saved = put("/api/workspaces/" + ws + "/llm",
                map("provider", "OPENAI", "model", "gpt-4o-mini", "apiKey", apiKey), tenant.token());
        assertThat(saved.status()).as(saved.raw()).isEqualTo(200);
        assertThat(saved.body().path("configured").asBoolean()).isTrue();
        assertThat(saved.text("provider")).isEqualTo("OPENAI");
        assertThat(saved.text("model")).isEqualTo("gpt-4o-mini");
        assertThat(saved.text("keyHint")).contains("••••");
        assertThat(saved.raw()).doesNotContain(apiKey);
        String hint = saved.text("keyHint");
        assertThat(get("/api/workspaces/" + ws + "/overview", tenant.token()).body().path("llmConfigured").asBoolean())
                .isTrue();

        // Ciphertext at rest is not the plaintext.
        String ciphertext = jdbc.sql("SELECT api_key_ciphertext FROM llm_settings WHERE workspace_id = :ws")
                .param("ws", ws).query(String.class).single();
        assertThat(ciphertext).doesNotContain(apiKey).isNotBlank();

        // The key never appears in the audit log either.
        Res audit = get("/api/workspaces/" + ws + "/audit?limit=100", tenant.token());
        assertThat(audit.raw()).doesNotContain(apiKey);

        // Updating the model without a key keeps the stored key (same hint, still configured).
        Res updated = put("/api/workspaces/" + ws + "/llm",
                map("provider", "OPENAI", "model", "gpt-4.1-mini"), tenant.token());
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.text("model")).isEqualTo("gpt-4.1-mini");
        assertThat(updated.body().path("configured").asBoolean()).isTrue();
        assertThat(updated.text("keyHint")).isEqualTo(hint);
        assertThat(updated.raw()).doesNotContain(apiKey);

        // Switching provider with a new key replaces the old one.
        String secondKey = "sk-ant-new-key-0123456789abcdef";
        Res switched = put("/api/workspaces/" + ws + "/llm",
                map("provider", "ANTHROPIC", "model", "claude-sonnet-4-5", "apiKey", secondKey), tenant.token());
        assertThat(switched.status()).isEqualTo(200);
        assertThat(switched.text("provider")).isEqualTo("ANTHROPIC");
        assertThat(switched.raw()).doesNotContain(secondKey);

        // Removing the key clears the settings and audit records the lifecycle.
        Res cleared = delete("/api/workspaces/" + ws + "/llm", tenant.token());
        assertThat(cleared.status()).isEqualTo(200);
        Res after = get("/api/workspaces/" + ws + "/llm", tenant.token());
        assertThat(after.body().path("configured").asBoolean()).isFalse();
        assertThat(get("/api/workspaces/" + ws + "/overview", tenant.token()).body().path("llmConfigured").asBoolean())
                .isFalse();

        Res auditTypes = get("/api/workspaces/" + ws + "/audit?limit=100", tenant.token());
        assertThat(auditTypes.raw()).doesNotContain(apiKey).doesNotContain(secondKey)
                .contains("llm.settings_updated").contains("llm.settings_cleared");
        assertThat(post("/api/workspaces/" + ws + "/audit/verify", null, tenant.token()).body().path("valid").asBoolean())
                .isTrue();
    }

    @Test
    void openCodeGoKeyCanBeConfiguredWithoutCustomBaseUrl() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();
        String key = "oc_sk_opencode_go_test_0123456789abcdef";

        Res saved = put("/api/workspaces/" + ws + "/llm",
                map("provider", "OPENCODE_GO", "model", "glm-5.2", "apiKey", key), tenant.token());
        assertThat(saved.status()).as(saved.raw()).isEqualTo(200);
        assertThat(saved.text("provider")).isEqualTo("OPENCODE_GO");
        assertThat(saved.text("model")).isEqualTo("glm-5.2");
        assertThat(saved.body().path("baseUrl").asText("")).isEmpty();
        assertThat(saved.body().path("configured").asBoolean()).isTrue();
        assertThat(saved.text("keyHint")).contains("••••");
        assertThat(saved.raw()).doesNotContain(key);

        String ciphertext = jdbc.sql("SELECT api_key_ciphertext FROM llm_settings WHERE workspace_id = :ws")
                .param("ws", ws).query(String.class).single();
        assertThat(ciphertext).doesNotContain(key).isNotBlank();

        // Optional base URL override is accepted for gateways / legacy aliases.
        Res overridden = put("/api/workspaces/" + ws + "/llm",
                map("provider", "OPENCODE_GO", "model", "glm-5.2", "baseUrl", "https://opencode.ai/zen/go/v1"),
                tenant.token());
        assertThat(overridden.status()).as(overridden.raw()).isEqualTo(200);
        assertThat(overridden.text("baseUrl")).isEqualTo("https://opencode.ai/zen/go/v1");
        assertThat(overridden.body().path("configured").asBoolean()).isTrue();

        assertThat(put("/api/workspaces/" + ws + "/llm",
                map("provider", "OPENCODE_GO", "model", "glm-5.2", "baseUrl", "ftp://bad"), tenant.token()).status())
                .isEqualTo(400);
    }

    @Test
    void agentsCanBeCreatedDisabledAndEnabled() {
        Tenant tenant = signup();
        String ws = tenant.workspaceId();

        assertThat(post("/api/workspaces/" + ws + "/agents", map("name", "  ", "description", "no name"), tenant.token())
                .status()).isEqualTo(400);
        assertThat(post("/api/workspaces/" + ws + "/agents", map("name", "x".repeat(200)), tenant.token()).status())
                .isEqualTo(400);

        Res created = post("/api/workspaces/" + ws + "/agents",
                map("name", "Triage Bot", "description", "Classifies inbound tickets"), tenant.token());
        assertThat(created.status()).isEqualTo(201);
        String agentId = created.body().path("agent").path("id").asText();
        assertThat(created.body().path("agent").path("name").asText()).isEqualTo("Triage Bot");
        assertThat(created.body().path("agent").path("status").asText()).isEqualTo("ACTIVE");
        assertThat(created.text("clientSecret")).startsWith("auc_sk_");
        assertThat(created.body().path("agent").path("secretPrefix").asText()).isNotBlank();

        Res agents = get("/api/workspaces/" + ws + "/agents", tenant.token());
        assertThat(agents.body()).hasSize(2);
        assertThat(agents.raw()).doesNotContain(created.text("clientSecret"));

        Res disabled = post("/api/workspaces/" + ws + "/agents/" + agentId + "/disable", null, tenant.token());
        assertThat(disabled.status()).isEqualTo(200);
        assertThat(disabled.text("status")).isEqualTo("DISABLED");
        // Minting a test token for a disabled agent is refused.
        Res mintDisabled = post("/api/workspaces/" + ws + "/agents/" + agentId + "/token",
                map("intent", "Check order"), tenant.token());
        assertThat(mintDisabled.status()).isEqualTo(403);
        assertThat(mintDisabled.text("error")).isEqualTo("agent_disabled");

        Res enabled = post("/api/workspaces/" + ws + "/agents/" + agentId + "/enable", null, tenant.token());
        assertThat(enabled.status()).isEqualTo(200);
        assertThat(enabled.text("status")).isEqualTo("ACTIVE");

        // Admin convenience token is bound to the supplied intent and works at the gateway.
        Res minted = post("/api/workspaces/" + ws + "/agents/" + agentId + "/token",
                map("intent", "Refund $30 for order 1042"), tenant.token());
        assertThat(minted.status()).isEqualTo(200);
        assertThat(minted.text("accessToken")).isNotBlank();
        assertThat(minted.text("intentId")).isNotBlank();
        Res call = gateway(minted.text("accessToken"), "billing.issue_refund", refundArgs(30));
        assertThat(call.status()).isEqualTo(200);
        assertThat(call.text("decision")).isEqualTo("ALLOW");

        assertThat(get("/api/workspaces/" + ws + "/agents/nope", tenant.token()).status()).isEqualTo(404);
        assertThat(post("/api/workspaces/" + ws + "/agents/" + agentId + "/enable", null, signup().token()).status())
                .isEqualTo(404);
    }
}
