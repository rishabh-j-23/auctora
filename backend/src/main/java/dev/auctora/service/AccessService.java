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
    private final TeamService teamService;

    public AccessService(JdbcClient jdbc, @Qualifier("bootstrapJdbcClient") JdbcClient bootstrap,
                         TeamService teamService) {
        this.jdbc = jdbc;
        this.bootstrap = bootstrap;
        this.teamService = teamService;
    }

    public String requireMember(String userId, String workspaceId) {
        return findRole(userId, workspaceId)
                .orElseThrow(() -> ApiException.notFound("workspace_not_found", "Workspace not found."));
    }

    public String requireAdmin(String userId, String workspaceId) {
        teamService.requireTeamAdmin(workspaceId, userId);
        return requireMember(userId, workspaceId);
    }

    /** Global OWNER gate for instance-level settings (no workspace in the request path). */
    public void requireInstanceAdmin(String userId) {
        teamService.requireGlobalAdmin(userId);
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
