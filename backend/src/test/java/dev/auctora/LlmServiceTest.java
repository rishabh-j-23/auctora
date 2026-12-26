package dev.auctora;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.auctora.service.AuditService;
import dev.auctora.service.CryptoService;
import dev.auctora.service.LlmService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

class LlmServiceTest {

    @Test
    void openCodeGoSendsBearerAuthAndStableSessionHeader() throws IOException {
        List<String> paths = new ArrayList<>();
        List<String> authHeaders = new ArrayList<>();
        List<String> sessionHeaders = new ArrayList<>();
        AtomicReference<String> body = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI().getPath());
            authHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
            sessionHeaders.add(exchange.getRequestHeaders().getFirst("x-opencode-session"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"OK\"}}]}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            LlmService service = spy(new LlmService(mock(JdbcClient.class), mock(CryptoService.class),
                    mock(AuditService.class), new ObjectMapper()));
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            doReturn(Optional.of(new LlmService.ActiveSettings("ws-test", "OPENCODE_GO", "glm-5.2", base, "oc_sk_test")))
                    .when(service).activeSettings("ws-test");

            assertThat(service.complete("ws-test", "system", "Reply OK")).isEqualTo("OK");
            assertThat(service.complete("ws-test", "system", "Reply OK again")).isEqualTo("OK");

            assertThat(paths).containsExactly("/v1/chat/completions", "/v1/chat/completions");
            assertThat(authHeaders).containsExactly("Bearer oc_sk_test", "Bearer oc_sk_test");
            assertThat(sessionHeaders).hasSize(2).doesNotContainNull();
            assertThat(sessionHeaders.get(0)).startsWith("ses_auctora_").isEqualTo(sessionHeaders.get(1));
            assertThat(body.get()).contains("\"model\":\"glm-5.2\"");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openCodeGoIsAnAcceptedProvider() {
        assertThat(LlmService.PROVIDERS).contains("OPENCODE_GO");
    }
}
