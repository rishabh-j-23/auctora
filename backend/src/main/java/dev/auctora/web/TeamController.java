package dev.auctora.web;

import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import dev.auctora.config.AuthUser;
import dev.auctora.service.AccessService;
import dev.auctora.service.CryptoService;
import dev.auctora.service.TeamService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Team membership management with simple RBAC: OWNER (global admin), ADMIN (team admin), MEMBER (read-only). */
@RestController
@RequestMapping("/api/workspaces/{workspaceId}/team")
public class TeamController {
    private final JdbcClient jdbc;
    private final JdbcClient bootstrap;
    private final TeamService teamService;
    private final AccessService access;
    private final PasswordEncoder encoder;

    public TeamController(JdbcClient jdbc, @Qualifier("bootstrapJdbcClient") JdbcClient bootstrap,
                          TeamService teamService, AccessService access, PasswordEncoder encoder) {
        this.jdbc = jdbc;
        this.bootstrap = bootstrap;
        this.teamService = teamService;
        this.access = access;
        this.encoder = encoder;
    }

    @GetMapping
    public Map<String, Object> team(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId) {
        access.requireMember(user.id(), workspaceId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("team", teamService.team(workspaceId));
        out.put("members", members(workspaceId));
        out.put("roles", teamService.roles());
        out.put("role", access.requireMember(user.id(), workspaceId));
        return out;
    }

    /** Adds an existing user by email, or creates a new account and returns its one-time generated password. */
    @PostMapping("/members")
    public Map<String, Object> addMember(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                         @RequestBody MemberRequest request) {
        access.requireAdmin(user.id(), workspaceId);
        if (request == null || request.email() == null || !request.email().contains("@")) {
            throw ApiException.badRequest("invalid_email", "A valid member email is required.");
        }
        String role = TeamService.normalizeRole(request.role());
        // Only an OWNER can grant OWNER; a team ADMIN can grant ADMIN or MEMBER.
        if ("OWNER".equals(role)) teamService.requireGlobalAdmin(user.id());

        String email = request.email().trim().toLowerCase();
        Optional<UserRow> existing = bootstrap.sql("SELECT id, name, email FROM users WHERE email = :email")
                .param("email", email)
                .query((rs, rowNum) -> new UserRow(rs.getString("id"), rs.getString("name"), rs.getString("email")))
                .optional();
        String invitePassword = null;
        String userId;
        String name;
        if (existing.isPresent()) {
            userId = existing.get().id();
            name = existing.get().name();
        } else {
            userId = Ids.uuid();
            name = request.name() == null || request.name().isBlank() ? email.split("@")[0] : request.name().trim();
            String password = request.password() == null || request.password().isBlank()
                    ? CryptoService.randomSecret("auctora-invite-", 24)
                    : request.password();
            if (password.length() < 8) {
                throw ApiException.badRequest("weak_password", "Password must be at least 8 characters.");
            }
            invitePassword = request.password() == null || request.password().isBlank() ? password : null;
            bootstrap.sql("INSERT INTO users (id, email, name, password_hash, created_at) VALUES (:id, :email, :name, :hash, :at)")
                    .param("id", userId).param("email", email).param("name", name)
                    .param("hash", encoder.encode(password)).param("at", Ids.now()).update();
        }
        Integer already = jdbc.sql("SELECT COUNT(*) FROM memberships WHERE workspace_id = :ws AND user_id = :user")
                .param("ws", workspaceId).param("user", userId).query(Integer.class).single();
        if (already != null && already > 0) {
            throw ApiException.conflict("already_a_member", "That user is already in this team.");
        }
        jdbc.sql("INSERT INTO memberships (workspace_id, user_id, role, created_at) VALUES (:ws, :user, :role, :at)")
                .param("ws", workspaceId).param("user", userId).param("role", role).param("at", Ids.now()).update();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("member", Map.of("userId", userId, "email", email, "name", name, "role", role));
        if (invitePassword != null) {
            // Returned once to the inviting admin; no SMTP is configured in self-hosted mode.
            out.put("generatedPassword", invitePassword);
        }
        return out;
    }

    @PatchMapping("/members/{userId}")
    public Map<String, Object> changeRole(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                          @PathVariable String userId, @RequestBody RoleChangeRequest request) {
        access.requireAdmin(user.id(), workspaceId);
        String role = TeamService.normalizeRole(request == null ? null : request.role());
        if ("OWNER".equals(role)) teamService.requireGlobalAdmin(user.id());
        String current = access.requireMember(userId, workspaceId);
        if ("OWNER".equals(current) && !"OWNER".equals(role)) ensureNotLastOwner(workspaceId);
        jdbc.sql("UPDATE memberships SET role = :role WHERE workspace_id = :ws AND user_id = :user")
                .param("role", role).param("ws", workspaceId).param("user", userId).update();
        return Map.of("userId", userId, "role", role);
    }

    @DeleteMapping("/members/{userId}")
    public Map<String, Object> removeMember(@AuthenticationPrincipal AuthUser user, @PathVariable String workspaceId,
                                            @PathVariable String userId) {
        access.requireAdmin(user.id(), workspaceId);
        String current = access.requireMember(userId, workspaceId);
        if ("OWNER".equals(current)) ensureNotLastOwner(workspaceId);
        jdbc.sql("DELETE FROM memberships WHERE workspace_id = :ws AND user_id = :user")
                .param("ws", workspaceId).param("user", userId).update();
        return Map.of("removed", true, "userId", userId);
    }

    private List<Map<String, Object>> members(String workspaceId) {
        return jdbc.sql("""
                        SELECT u.id, u.email, u.name, m.role, m.created_at
                        FROM memberships m JOIN users u ON u.id = m.user_id
                        WHERE m.workspace_id = :ws ORDER BY m.created_at ASC
                        """)
                .param("ws", workspaceId)
                .query((rs, rowNum) -> Map.<String, Object>of(
                        "userId", rs.getString("id"),
                        "email", rs.getString("email"),
                        "name", rs.getString("name"),
                        "role", rs.getString("role"),
                        "createdAt", rs.getObject("created_at", OffsetDateTime.class)))
                .list();
    }

    private void ensureNotLastOwner(String workspaceId) {
        Integer owners = jdbc.sql("SELECT COUNT(*) FROM memberships WHERE workspace_id = :ws AND role = 'OWNER'")
                .param("ws", workspaceId).query(Integer.class).single();
        if (owners != null && owners <= 1) {
            throw ApiException.conflict("last_owner", "A workspace must keep at least one OWNER.");
        }
    }

    private record UserRow(String id, String name, String email) {
    }

    public record MemberRequest(String email, String name, String password, String role) {
    }

    public record RoleChangeRequest(String role) {
    }
}
