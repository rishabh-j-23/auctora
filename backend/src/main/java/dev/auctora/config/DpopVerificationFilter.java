package dev.auctora.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import dev.auctora.service.CryptoService;
import dev.auctora.service.DpopService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Verifies RFC 9449-style DPoP proofs on authenticated gateway calls and binds them to the
 * token's {@code dpop_jkt} claim. Runs after the resource server's bearer filter.
 */
@Component
public class DpopVerificationFilter extends OncePerRequestFilter {
    private final DpopService dpop;
    private final ObjectMapper mapper;

    public DpopVerificationFilter(DpopService dpop, ObjectMapper mapper) {
        this.dpop = dpop;
        this.mapper = mapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (dpop.enabled() && authentication instanceof JwtAuthenticationToken jwtAuth) {
            try {
                String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
                String accessToken = authorization == null || !authorization.startsWith("Bearer ")
                        ? null
                        : authorization.substring("Bearer ".length());
                String proofJkt = dpop.verify(request.getHeader("DPoP"), request.getMethod(),
                        request.getRequestURL().toString(), accessToken);
                String tokenJkt = DpopService.thumbprintFromToken(jwtAuth.getToken());
                if (tokenJkt == null || !CryptoService.constantTimeEquals(proofJkt, tokenJkt)) {
                    throw ApiException.unauthorized("invalid_dpop_proof",
                            "DPoP proof key does not match the token's dpop_jkt.");
                }
            } catch (ApiException ex) {
                writeError(request, response, ex.getCode(), ex.getMessage());
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private void writeError(HttpServletRequest request, HttpServletResponse response, String code, String message)
            throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"auctora\"");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        Map<String, Object> body = new LinkedHashMap<>();
        if ("/gateway/mcp".equals(request.getRequestURI())) {
            Map<String, Object> rpcError = new LinkedHashMap<>();
            rpcError.put("code", -32001);
            rpcError.put("message", message);
            body.put("jsonrpc", "2.0");
            body.put("id", null);
            body.put("error", rpcError);
        } else {
            body.put("error", code);
            body.put("message", message);
        }
        response.getWriter().write(mapper.writeValueAsString(body));
    }
}
