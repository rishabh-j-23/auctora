package dev.auctora.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.config.LimitedBodyHttpServletRequestWrapper.PayloadTooLargeException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Edge hardening applied ahead of Spring Security: security headers, per-client fixed-window rate
 * limits and a request body size cap on mutating API/gateway endpoints.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class HardeningFilter extends OncePerRequestFilter {
    public static final String CSP =
            "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
                    + "img-src 'self' data:; font-src 'self' data:; connect-src 'self'; "
                    + "frame-ancestors 'none'; base-uri 'self'; form-action 'self'";

    private final AppProperties properties;
    private final InstanceSettingsService settings;
    private final RateLimitService rateLimiter;
    private final ObjectMapper objectMapper;

    public HardeningFilter(AppProperties properties, InstanceSettingsService settings,
                           RateLimitService rateLimiter, ObjectMapper objectMapper) {
        this.properties = properties;
        this.settings = settings;
        this.rateLimiter = rateLimiter;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        addSecurityHeaders(response);

        String path = request.getRequestURI();
        boolean mutating = "POST".equals(request.getMethod())
                || "PUT".equals(request.getMethod())
                || "PATCH".equals(request.getMethod());
        boolean apiPath = path.startsWith("/api/") || path.startsWith("/gateway/");
        InstanceSettingsService.Config config = settings.get();
        int maxBodyBytes = config.maxBodyBytes();

        if (mutating && apiPath && request.getContentLengthLong() > maxBodyBytes) {
            writeError(response, 413, "payload_too_large",
                    "Request body exceeds the " + maxBodyBytes + " byte limit.");
            return;
        }

        Bucket bucket = apiPath ? bucketFor(path) : null;
        // Rate limits are server-enforced: never user-editable via the dashboard.
        AppProperties.RateLimit limits = properties.getRateLimit();
        if (bucket != null) {
            Duration window = Duration.ofSeconds(limits.getWindowSeconds());
            RateLimitService.Decision decision = rateLimiter.check(
                    bucket.name() + ":" + clientIp(request), bucket.limit(limits), window);
            response.setHeader("X-RateLimit-Limit", String.valueOf(decision.limit()));
            response.setHeader("X-RateLimit-Remaining", String.valueOf(decision.remaining()));
            response.setHeader("X-RateLimit-Reset",
                    String.valueOf(Instant.now().plusSeconds(decision.retryAfterSeconds()).getEpochSecond()));
            if (!decision.allowed()) {
                response.setHeader("Retry-After", String.valueOf(decision.retryAfterSeconds()));
                writeError(response, 429, "rate_limited", "Too many requests. Try again later.");
                return;
            }
        }

        HttpServletRequest bodyLimited = mutating && apiPath
                ? new LimitedBodyHttpServletRequestWrapper(request, maxBodyBytes)
                : request;
        try {
            chain.doFilter(bodyLimited, response);
        } catch (PayloadTooLargeException ex) {
            writeError(response, 413, "payload_too_large",
                    "Request body exceeds the " + maxBodyBytes + " byte limit.");
        }
    }

    private void addSecurityHeaders(HttpServletResponse response) {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        response.setHeader("Content-Security-Policy", CSP);
    }

    private String clientIp(HttpServletRequest request) {
        if (properties.isTrustProxyHeaders()) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                return forwarded.split(",")[0].trim();
            }
        }
        String remote = request.getRemoteAddr();
        return remote == null || remote.isBlank() ? "unknown" : remote;
    }

    private Bucket bucketFor(String path) {
        if (path.startsWith("/api/auth/")) return Bucket.AUTH;
        if (path.startsWith("/api/v1/tokens")) return Bucket.TOKEN_EXCHANGE;
        if (path.startsWith("/gateway/")) return Bucket.GATEWAY;
        if (path.startsWith("/api/")) return Bucket.API;
        return null;
    }

    private enum Bucket {
        AUTH, TOKEN_EXCHANGE, GATEWAY, API;

        int limit(AppProperties.RateLimit limits) {
            return switch (this) {
                case AUTH -> limits.getAuthPerMinute();
                case TOKEN_EXCHANGE -> limits.getTokenExchangePerMinute();
                case GATEWAY -> limits.getGatewayPerMinute();
                case API -> limits.getApiPerMinute();
            };
        }
    }

    private void writeError(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        if (response.isCommitted()) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", code);
        body.put("message", message);
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
