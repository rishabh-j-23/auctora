package dev.auctora.config;

import dev.auctora.common.ApiException;
import dev.auctora.service.JwtService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Establishes the workspace identity before Spring starts a transaction, so the first connection
 * borrowed by a request already has {@code app.tenant_id} set. Cleared in {@code finally}.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class TenantContextFilter extends OncePerRequestFilter {
    private final JwtService jwtService;

    public TenantContextFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        TenantContext.set(workspaceFor(request));
        try {
            chain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }

    private String workspaceFor(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path.startsWith("/gateway/")) {
            String authorization = request.getHeader("Authorization");
            if (authorization != null && authorization.startsWith("Bearer ")) {
                try {
                    var claims = jwtService.parse(authorization.substring(7));
                    if (JwtService.TYPE_AGENT.equals(claims.getClaim("typ"))) {
                        return claims.getStringClaim("workspace_id");
                    }
                } catch (ApiException | java.text.ParseException ignored) {
                    // The resource-server filter will emit the structured 401/403 response.
                }
            }
            return null;
        }
        if (path.startsWith("/api/workspaces/")) {
            String rest = path.substring("/api/workspaces/".length());
            int slash = rest.indexOf('/');
            String id = slash < 0 ? rest : rest.substring(0, slash);
            if (id.matches("[0-9a-fA-F-]{36}")) {
                return id;
            }
        }
        return null;
    }
}
