package dev.auctora.service;

import dev.auctora.common.ApiException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
public class AccessService {
    private final JdbcClient jdbc;
    private final JdbcClient bootstrap;

    public AccessService(JdbcClient jdbc, @Qualifier("bootstrapJdbcClient") JdbcClient bootstrap) {
        this.jdbc = jdbc;
        this.bootstrap = bootstrap;
    }

    public String requireMember(String userId, String workspaceId) {
        return findRole(userId, workspaceId)
                .orElseThrow(() -> ApiException.notFound("workspace_not_found", "Workspace not found."));
    }

    public String requireAdmin(String userId, String workspaceId) {
        String role = requireMember(userId, workspaceId);
        if (!isAdmin(role)) {
            throw ApiException.forbidden("admin_required", "Workspace admin role required.");
        }
        return role;
    }

    /** Global admin gate for instance-level settings (no workspace in the request path). */
    public void requireInstanceAdmin(String userId) {
        Boolean admin = bootstrap.sql("""
                        SELECT EXISTS (SELECT 1 FROM memberships
                                       WHERE user_id = :user AND role IN ('OWNER', 'ADMIN'))
                        """)
                .param("user", userId)
                .query(Boolean.class)
                .single();
        if (!Boolean.TRUE.equals(admin)) {
            throw ApiException.forbidden("admin_required", "Workspace admin role required.");
        }
    }

    public Optional<String> findRole(String userId, String workspaceId) {
        return jdbc.sql("SELECT role FROM memberships WHERE workspace_id = :ws AND user_id = :user")
                .param("ws", workspaceId)
                .param("user", userId)
                .query(String.class)
                .optional();
    }

    public static boolean isAdmin(String role) {
        return "OWNER".equals(role) || "ADMIN".equals(role);
    }
}
