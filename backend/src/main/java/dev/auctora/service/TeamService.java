package dev.auctora.service;

import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Simple three-role RBAC: OWNER (global admin), ADMIN (team admin), MEMBER (read-only). */
@Service
public class TeamService {
    public static final Set<String> ROLES = Set.of("OWNER", "ADMIN", "MEMBER");

    private final JdbcClient jdbc;
    private final JdbcClient bootstrap;

    public TeamService(JdbcClient jdbc, @Qualifier("bootstrapJdbcClient") JdbcClient bootstrap) {
        this.jdbc = jdbc;
        this.bootstrap = bootstrap;
    }

    public void initialize(String workspaceId, String createdBy) {
        jdbc.sql("INSERT INTO teams (id, workspace_id, name, created_by, created_at) VALUES (:id, :ws, :name, :by, :at)")
                .param("id", Ids.uuid())
                .param("ws", workspaceId)
                .param("name", "Workspace team")
                .param("by", createdBy)
                .param("at", Ids.now())
                .update();
    }

    public boolean isGlobalAdmin(String userId) {
        Boolean owner = bootstrap.sql("""
                        SELECT EXISTS (SELECT 1 FROM memberships WHERE user_id = :user AND role = 'OWNER')
                        """)
                .param("user", userId).query(Boolean.class).single();
        return Boolean.TRUE.equals(owner);
    }

    /** Only OWNER/ADMIN members of this workspace may administer it (no cross-tenant override). */
    public void requireTeamAdmin(String workspaceId, String userId) {
        String role = jdbc.sql("SELECT role FROM memberships WHERE workspace_id = :ws AND user_id = :user")
                .param("ws", workspaceId).param("user", userId)
                .query(String.class).optional()
                .orElseThrow(() -> ApiException.notFound("workspace_not_found", "Workspace not found."));
        if (!"OWNER".equals(role) && !"ADMIN".equals(role)) {
            throw ApiException.forbidden("admin_required", "Workspace admin role required.");
        }
    }

    public void requireGlobalAdmin(String userId) {
        if (!isGlobalAdmin(userId)) {
            throw ApiException.forbidden("admin_required", "Owner role required.");
        }
    }

    public static String normalizeRole(String role) {
        String value = role == null || role.isBlank() ? "MEMBER" : role.trim().toUpperCase();
        if (!ROLES.contains(value)) {
            throw ApiException.badRequest("invalid_role", "Role must be OWNER, ADMIN or MEMBER.");
        }
        return value;
    }

    public Map<String, Object> team(String workspaceId) {
        return jdbc.sql("SELECT id, name, created_by, created_at FROM teams WHERE workspace_id = :ws")
                .param("ws", workspaceId)
                .query((rs, rowNum) -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("id", rs.getString("id"));
                    out.put("name", rs.getString("name"));
                    out.put("createdBy", rs.getString("created_by"));
                    out.put("createdAt", rs.getObject("created_at", OffsetDateTime.class));
                    return out;
                }).optional().orElse(Map.of("id", "", "name", "Workspace team"));
    }

    public List<Map<String, Object>> roles() {
        return List.of(
                Map.of("name", "OWNER", "description", "Global admin: all workspaces, members and instance settings"),
                Map.of("name", "ADMIN", "description", "Team admin: manage members and resources in their workspace"),
                Map.of("name", "MEMBER", "description", "Read-only access to workspace data and audit log"));
    }
}
