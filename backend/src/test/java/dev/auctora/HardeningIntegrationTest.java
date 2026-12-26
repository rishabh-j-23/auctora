package dev.auctora;

import dev.auctora.config.LimitedBodyHttpServletRequestWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "auctora.rate-limit.window-seconds=60",
        "auctora.rate-limit.auth-per-minute=2",
        "auctora.rate-limit.token-exchange-per-minute=2",
        "auctora.rate-limit.gateway-per-minute=2",
        "auctora.rate-limit.api-per-minute=100",
        "auctora.request.max-body-bytes=1024",
        "auctora.trust-proxy-headers=true"
})
class HardeningIntegrationTest {
    private static final AtomicInteger IP_SEQUENCE = new AtomicInteger(1);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private org.springframework.jdbc.core.simple.JdbcClient jdbc;

    @org.junit.jupiter.api.BeforeEach
    void clearSettingsOverrides() {
        jdbc.sql("DELETE FROM instance_settings").update();
    }

    private String nextIp() {
        return "198.51.100." + IP_SEQUENCE.getAndIncrement();
    }

    private String signupBody(String email) {
        return "{\"name\":\"Rate Test\",\"email\":\"" + email + "\",\"password\":\"correct-horse-42\"}";
    }

    @Test
    void authEndpointsAreRateLimitedWithRetryAfterHeaders() throws Exception {
        String ip = nextIp();
        for (int i = 1; i <= 2; i++) {
            MvcResult allowed = mockMvc.perform(post("/api/auth/signup")
                            .header("X-Forwarded-For", ip)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(signupBody("rl-" + ip + "-" + i + "@example.com")))
                    .andReturn();
            assertThat(allowed.getResponse().getStatus()).isEqualTo(200);
            assertThat(allowed.getResponse().getHeader("X-RateLimit-Remaining")).isEqualTo(String.valueOf(2 - i));
        }
        MvcResult limited = mockMvc.perform(post("/api/auth/signup")
                        .header("X-Forwarded-For", ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(signupBody("rl-" + ip + "-3@example.com")))
                .andReturn();
        assertThat(limited.getResponse().getStatus()).isEqualTo(429);
        assertThat(limited.getResponse().getContentAsString()).contains("rate_limited");
        assertThat(limited.getResponse().getHeader("Retry-After")).isNotBlank();
        assertThat(limited.getResponse().getHeader("X-RateLimit-Remaining")).isEqualTo("0");
    }

    @Test
    void gatewayAndTokenExchangeHaveIndependentBuckets() throws Exception {
        String ip = nextIp();
        String action = "{\"tool\":\"billing.get_order\",\"arguments\":{\"orderId\":\"1042\"}}";
        String exchange = "{\"clientId\":\"x\",\"clientSecret\":\"y\",\"intent\":\"test\"}";

        for (int i = 0; i < 2; i++) {
            assertThat(mockMvc.perform(post("/gateway/v1/actions")
                            .header("X-Forwarded-For", ip)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(action))
                    .andReturn().getResponse().getStatus()).isEqualTo(401);
            assertThat(mockMvc.perform(post("/api/v1/tokens")
                            .header("X-Forwarded-For", ip)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(exchange))
                    .andReturn().getResponse().getStatus()).isEqualTo(401);
        }

        MvcResult gwLimited = mockMvc.perform(post("/gateway/v1/actions")
                        .header("X-Forwarded-For", ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(action))
                .andReturn();
        assertThat(gwLimited.getResponse().getStatus()).isEqualTo(429);
        assertThat(gwLimited.getResponse().getContentAsString()).contains("rate_limited");

        MvcResult tokenLimited = mockMvc.perform(post("/api/v1/tokens")
                        .header("X-Forwarded-For", ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(exchange))
                .andReturn();
        assertThat(tokenLimited.getResponse().getStatus()).isEqualTo(429);
    }

    @Test
    void oversizedBodiesAreRejectedWith413() throws Exception {
        String oversized = "{\"padding\":\"" + "x".repeat(1200) + "\"}";
        MvcResult result = mockMvc.perform(post("/api/auth/signup")
                        .header("X-Forwarded-For", nextIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversized))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(413);
        assertThat(result.getResponse().getContentAsString()).contains("payload_too_large");
    }

    @Test
    void streamingBodyWrapperEnforcesLimitWithoutContentLength() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/signup");
        request.setContent("0123456789".getBytes(StandardCharsets.UTF_8));
        LimitedBodyHttpServletRequestWrapper wrapper = new LimitedBodyHttpServletRequestWrapper(request, 5);
        assertThatThrownBy(() -> wrapper.getInputStream().readAllBytes())
                .isInstanceOf(LimitedBodyHttpServletRequestWrapper.PayloadTooLargeException.class);
    }

    @Test
    void securityHeadersArePresentOnSpaAndApiResponses() throws Exception {
        for (String path : new String[]{"/", "/api/me"}) {
            MvcResult result = mockMvc.perform(get(path)).andReturn();
            var headers = result.getResponse();
            assertThat(headers.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(headers.getHeader("X-Frame-Options")).isEqualTo("DENY");
            assertThat(headers.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
            assertThat(headers.getHeader("Content-Security-Policy"))
                    .contains("default-src 'self'", "frame-ancestors 'none'");
            assertThat(headers.getHeader("Permissions-Policy")).contains("camera=()");
        }
    }
}
