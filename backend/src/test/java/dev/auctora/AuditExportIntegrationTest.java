package dev.auctora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.auctora.config.AppProperties;
import dev.auctora.config.InstanceSettingsService;
import dev.auctora.config.StartupChecks;
import dev.auctora.service.AuditExportService;
import dev.auctora.service.AuditService;
import dev.auctora.service.AuthService;
import dev.auctora.service.CryptoService;
import dev.auctora.service.SeedService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class AuditExportIntegrationTest {
    private static final String SECRET = "siem-shared-secret-for-tests-0123456789";

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private CryptoService crypto;

    @Autowired
    private AuditService audit;

    @Autowired
    private AuthService auth;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private InstanceSettingsService settings;

    @Autowired
    private AuditExportService exporter;

    @Autowired
    private SeedService seedService;

    private record Captured(String body, String sequenceRange, String signature, String workspaceHeader) {
    }

    private void configureExport(String url) {
        settings.update(new InstanceSettingsService.SettingsUpdate(
                null, null, null, null, null, url, url.isBlank() ? "" : SECRET,
                null, null, 10, null, null), "test");
    }

    @Test
    void pushesSignedNdjsonBatchesAndRetriesWithoutAdvancingCursorOnFailure() throws Exception {
        var signupResult = auth.signup("Export Tester", "export-" + UUID.randomUUID() + "@example.com",
                "correct-horse-42");
        String ws = signupResult.activeWorkspaceId();
        dev.auctora.config.TenantContext.runWith(ws,
                () -> seedService.seedDemo(ws, signupResult.user().id()));

        AtomicReference<Captured> captured = new AtomicReference<>();
        AtomicInteger statusCode = new AtomicInteger(200);
        AtomicInteger calls = new AtomicInteger();
        HttpServer receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        receiver.createContext("/audit", exchange -> {
            calls.incrementAndGet();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            captured.set(new Captured(body,
                    exchange.getRequestHeaders().getFirst("X-Auctora-Sequence-Range"),
                    exchange.getRequestHeaders().getFirst("X-Auctora-Signature"),
                    exchange.getRequestHeaders().getFirst("X-Auctora-Workspace-Id")));
            int status = statusCode.get();
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        receiver.start();
        try {
            String url = "http://127.0.0.1:" + receiver.getAddress().getPort() + "/audit";
            configureExport(url);

            int sent = exporter.exportWorkspace(ws);
            assertThat(sent).isGreaterThan(0);
            Captured first = captured.get();
            assertThat(first.workspaceHeader()).isEqualTo(ws);
            assertThat(first.signature()).startsWith("sha256=");
            String[] lines = first.body().split("\n");
            assertThat(lines).hasSize(sent);
            long firstSeq = mapper.readTree(lines[0]).get("seq").asLong();
            long lastSeq = mapper.readTree(lines[lines.length - 1]).get("seq").asLong();
            assertThat(first.sequenceRange()).isEqualTo(firstSeq + "-" + lastSeq);

            String canonical = "auctora-audit-export-v1|" + ws + "|" + firstSeq + "|" + lastSeq + "|" + first.body();
            String expected = crypto.signWithSecret(SECRET, canonical);
            assertThat(first.signature()).isEqualTo("sha256=" + expected);
            JsonNode event = mapper.readTree(lines[0]);
            assertThat(event.get("workspaceId").asText()).isEqualTo(ws);
            assertThat(event.get("hash").asText()).hasSize(64);

            // Cursor advanced: no further events to send.
            assertThat(exporter.exportWorkspace(ws)).isZero();
            assertThat(calls.get()).isEqualTo(1);

            // A failed delivery must not advance the cursor.
            audit.log(ws, "test.export_marker", Map.of("note", "after first batch"));
            statusCode.set(500);
            assertThatThrownBy(() -> exporter.exportWorkspace(ws)).isInstanceOf(RuntimeException.class);
            statusCode.set(200);
            assertThat(exporter.exportWorkspace(ws)).isEqualTo(1);
            Captured retry = captured.get();
            assertThat(retry.sequenceRange()).isEqualTo((lastSeq + 1) + "-" + (lastSeq + 1));
            assertThat(retry.body().split("\n")).hasSize(1);
            assertThat(mapper.readTree(retry.body()).get("type").asText()).isEqualTo("test.export_marker");
        } finally {
            settings.resetToEnvironment();
            receiver.stop(0);
        }
    }

    @Test
    void startupCheckRequiresHttpsForNonLoopbackExportUrl() {
        AppProperties properties = new AppProperties();
        properties.setJwtSecret("strong-jwt-secret-for-startup-check-0123456789abcdef");
        properties.setMasterKey("strong-master-key-for-startup-check-0123456789");
        properties.getAuditExport().setUrl("http://siem.example.com/audit");
        var env = new org.springframework.mock.env.MockEnvironment();
        env.setActiveProfiles("prod");
        StartupChecks checks = new StartupChecks(properties, env);
        assertThatThrownBy(() -> checks.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTPS");
    }
}
