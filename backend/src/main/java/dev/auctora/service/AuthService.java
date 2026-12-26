package dev.auctora.service;

import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import dev.auctora.config.TenantContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.List;

@Service
public class AuthService {
    private final JdbcClient jdbc;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuditService audit;
    private final TeamService teamService;
    private final TransactionTemplate bootstrapTransactions;

    public AuthService(@Qualifier("bootstrapJdbcClient") JdbcClient jdbc, PasswordEncoder passwordEncoder,
                       JwtService jwtService, AuditService audit, TeamService teamService,
                       @Qualifier("bootstrapTransactionManager") PlatformTransactionManager bootstrapManager) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.audit = audit;
        this.teamService = teamService;
        this.bootstrapTransactions = new TransactionTemplate(bootstrapManager);
    }

    public AuthResult signup(String name, String email, String password) {
        return signup(name, email, password, null);
    }

    public AuthResult signup(String name, String email, String password, String requestedWorkspaceName) {
        String normalizedEmail = normalizeEmail(email);
        if (name == null || name.isBlank()) {
            throw ApiException.badRequest("invalid_name", "Your name is required.");
        }
        if (password == null || password.length() < 8) {
            throw ApiException.badRequest("weak_password", "Password must be at least 8 characters.");
        }
        if (password.length() > 200) {
            throw ApiException.badRequest("invalid_password", "Password is too long.");
        }
        String userId = Ids.uuid();
        String workspaceId = Ids.uuid();
        OffsetDateTime now = Ids.now();
        String workspaceName = cleanWorkspaceName(requestedWorkspaceName);
        String slug = workspaceSlug(workspaceName, workspaceId);
        String hash = passwordEncoder.encode(password);

        // Bootstrap writes commit before team initialization so the RLS-enforced transaction
        // can see the new membership row through a separate pooled connection.
        final String[] signupRole = new String[]{"ADMIN"};
        bootstrapTransactions.executeWithoutResult(status -> {
            Integer existing = jdbc.sql("SELECT COUNT(*) FROM users WHERE email = :email")
                    .param("email", normalizedEmail)
                    .query(Integer.class)
                    .single();
            if (existing != null && existing > 0) {
                throw ApiException.conflict("email_taken", "An account with that email already exists.");
            }
            Integer userCount = jdbc.sql("SELECT COUNT(*) FROM users").query(Integer.class).single();
            // First account on a fresh installation is the global OWNER; later signups are team ADMINs.
            signupRole[0] = (userCount == null || userCount == 0) ? "OWNER" : "ADMIN";
            jdbc.sql("INSERT INTO users (id, email, name, password_hash, created_at) VALUES (:id, :email, :name, :hash, :at)")
                    .param("id", userId)
                    .param("email", normalizedEmail)
                    .param("name", name.trim())
                    .param("hash", hash)
                    .param("at", now)
                    .update();
            jdbc.sql("INSERT INTO workspaces (id, name, slug, owner_user_id, created_at) VALUES (:id, :name, :slug, :owner, :at)")
                    .param("id", workspaceId)
                    .param("name", workspaceName)
                    .param("slug", slug)
                    .param("owner", userId)
                    .param("at", now)
                    .update();
            jdbc.sql("INSERT INTO memberships (workspace_id, user_id, role, created_at) VALUES (:ws, :user, :role, :at)")
                    .param("ws", workspaceId)
                    .param("user", userId)
                    .param("role", signupRole[0])
                    .param("at", now)
                    .update();
        });

        try {
            TenantContext.runWith(workspaceId, () -> teamService.initialize(workspaceId, userId));
        } catch (RuntimeException ex) {
            rollbackBootstrapSignup(userId, workspaceId);
            throw ex;
        }

        UserView user = new UserView(userId, normalizedEmail, name.trim());
        String token = jwtService.issueHumanToken(userId, normalizedEmail, user.name());
        return new AuthResult(token, user, listWorkspaces(userId), workspaceId);
    }

    public AuthResult login(String email, String password) {
        String normalizedEmail = normalizeEmail(email);
        if (password == null) {
            throw ApiException.unauthorized("invalid_credentials", "Invalid email or password.");
        }
        UserRow row = jdbc.sql("SELECT id, email, name, password_hash FROM users WHERE email = :email")
                .param("email", normalizedEmail)
                .query((rs, rowNum) -> new UserRow(rs.getString("id"), rs.getString("email"),
                        rs.getString("name"), rs.getString("password_hash")))
                .optional()
                .orElseThrow(() -> ApiException.unauthorized("invalid_credentials", "Invalid email or password."));
        if (!passwordEncoder.matches(password, row.passwordHash())) {
            throw ApiException.unauthorized("invalid_credentials", "Invalid email or password.");
        }
        UserView user = new UserView(row.id(), row.email(), row.name());
        List<WorkspaceView> workspaces = listWorkspaces(row.id());
        String token = jwtService.issueHumanToken(row.id(), row.email(), row.name());
        String active = workspaces.isEmpty() ? null : workspaces.get(0).id();
        return new AuthResult(token, user, workspaces, active);
    }

    /** Issues an Auctora human JWT for an already-authenticated user (used by OIDC/SSO). */
    public AuthResult authResultForUser(String userId) {
        MeView me = me(userId);
        String token = jwtService.issueHumanToken(me.user().id(), me.user().email(), me.user().name());
        String active = me.workspaces().isEmpty() ? null : me.workspaces().get(0).id();
        return new AuthResult(token, me.user(), me.workspaces(), active);
    }

    /** Provisions a user + blank workspace for a first-time OIDC/SSO login (unusable local password). */
    public String provisionSsoUser(String name, String email) {
        String normalizedEmail = normalizeEmail(email);
        String rawDisplayName = (name == null || name.isBlank()) ? normalizedEmail.split("@")[0] : name.trim();
        final String displayName = rawDisplayName.length() > 120 ? rawDisplayName.substring(0, 120) : rawDisplayName;
        String userId = Ids.uuid();
        String workspaceId = Ids.uuid();
        OffsetDateTime now = Ids.now();
        String hash = passwordEncoder.encode(CryptoService.randomSecret("oidc-no-password-", 32));
        bootstrapTransactions.executeWithoutResult(status -> {
            jdbc.sql("INSERT INTO users (id, email, name, password_hash, created_at) VALUES (:id, :email, :name, :hash, :at)")
                    .param("id", userId).param("email", normalizedEmail).param("name", displayName)
                    .param("hash", hash).param("at", now).update();
            jdbc.sql("INSERT INTO workspaces (id, name, slug, owner_user_id, created_at) VALUES (:id, :name, :slug, :owner, :at)")
                    .param("id", workspaceId).param("name", "My Workspace")
                    .param("slug", "my-workspace-" + workspaceId.substring(0, 6))
                    .param("owner", userId).param("at", now).update();
            jdbc.sql("INSERT INTO memberships (workspace_id, user_id, role, created_at) VALUES (:ws, :user, 'ADMIN', :at)")
                    .param("ws", workspaceId).param("user", userId).param("at", now).update();
        });
        try {
            TenantContext.runWith(workspaceId, () -> teamService.initialize(workspaceId, userId));
        } catch (RuntimeException ex) {
            rollbackBootstrapSignup(userId, workspaceId);
            throw ex;
        }
        return userId;
    }

    public MeView me(String userId) {
        UserRow user = jdbc.sql("SELECT id, email, name, password_hash FROM users WHERE id = :id")
                .param("id", userId)
                .query((rs, rowNum) -> new UserRow(rs.getString("id"), rs.getString("email"),
                        rs.getString("name"), rs.getString("password_hash")))
                .optional()
                .orElseThrow(() -> ApiException.unauthorized("unauthorized", "Account no longer exists."));
        return new MeView(new UserView(user.id(), user.email(), user.name()), listWorkspaces(userId));
    }

    public WorkspaceView createWorkspace(String userId, String name) {
        if (name == null || name.isBlank() || name.length() > 100) {
            throw ApiException.badRequest("invalid_workspace", "Workspace name must be 1–100 characters.");
        }
        String workspaceId = Ids.uuid();
        String slug = name.trim().toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        if (slug.isEmpty()) {
            slug = "workspace";
        }
        slug = slug + "-" + workspaceId.substring(0, 6);
        final String finalSlug = slug;
        OffsetDateTime now = Ids.now();
        bootstrapTransactions.executeWithoutResult(status -> {
            jdbc.sql("INSERT INTO workspaces (id, name, slug, owner_user_id, created_at) VALUES (:id, :name, :slug, :owner, :at)")
                    .param("id", workspaceId)
                    .param("name", name.trim())
                    .param("slug", finalSlug)
                    .param("owner", userId)
                    .param("at", now)
                    .update();
            jdbc.sql("INSERT INTO memberships (workspace_id, user_id, role, created_at) VALUES (:ws, :user, 'OWNER', :at)")
                    .param("ws", workspaceId)
                    .param("user", userId)
                    .param("at", now)
                    .update();
        });
        try {
            TenantContext.runWith(workspaceId, () -> teamService.initialize(workspaceId, userId));
        } catch (RuntimeException ex) {
            bootstrapTransactions.executeWithoutResult(status -> {
                jdbc.sql("DELETE FROM memberships WHERE workspace_id = :ws").param("ws", workspaceId).update();
                jdbc.sql("DELETE FROM workspaces WHERE id = :ws").param("ws", workspaceId).update();
            });
            throw ex;
        }
        return new WorkspaceView(workspaceId, name.trim(), slug, "OWNER", now);
    }

    /** Cleans up bootstrap rows if RLS-scoped seeding fails after they committed. */
    private void rollbackBootstrapSignup(String userId, String workspaceId) {
        bootstrapTransactions.executeWithoutResult(status -> {
            jdbc.sql("DELETE FROM memberships WHERE workspace_id = :ws").param("ws", workspaceId).update();
            jdbc.sql("DELETE FROM workspaces WHERE id = :ws").param("ws", workspaceId).update();
            jdbc.sql("DELETE FROM users WHERE id = :user").param("user", userId).update();
        });
    }

    public List<WorkspaceView> listWorkspaces(String userId) {
        return jdbc.sql("""
                        SELECT w.id, w.name, w.slug, m.role, w.created_at
                        FROM workspaces w
                        JOIN memberships m ON m.workspace_id = w.id
                        WHERE m.user_id = :user
                        ORDER BY w.created_at ASC
                        """)
                .param("user", userId)
                .query((rs, rowNum) -> new WorkspaceView(
                        rs.getString("id"),
                        rs.getString("name"),
                        rs.getString("slug"),
                        rs.getString("role"),
                        rs.getObject("created_at", OffsetDateTime.class)))
                .list();
    }

    public void renameWorkspace(String workspaceId, String newName) {
        if (newName == null || newName.isBlank() || newName.length() > 100) {
            throw ApiException.badRequest("invalid_workspace", "Workspace name must be 1–100 characters.");
        }
        jdbc.sql("UPDATE workspaces SET name = :name WHERE id = :id")
                .param("name", newName.trim())
                .param("id", workspaceId)
                .update();
        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("name", newName.trim());
        audit.log(workspaceId, "workspace.renamed", payload);
    }

    public List<MemberView> listMembers(String workspaceId) {
        return jdbc.sql("""
                        SELECT u.id, u.email, u.name, m.role, m.created_at
                        FROM memberships m JOIN users u ON u.id = m.user_id
                        WHERE m.workspace_id = :ws ORDER BY m.created_at ASC
                        """)
                .param("ws", workspaceId)
                .query((rs, rowNum) -> new MemberView(rs.getString("id"), rs.getString("email"),
                        rs.getString("name"), rs.getString("role"),
                        rs.getObject("created_at", OffsetDateTime.class)))
                .list();
    }

    private String normalizeEmail(String email) {
        if (email == null || email.isBlank() || !email.contains("@")) {
            throw ApiException.badRequest("invalid_email", "A valid email address is required.");
        }
        return email.trim().toLowerCase();
    }

    private static String cleanWorkspaceName(String requested) {
        if (requested == null || requested.isBlank()) {
            return "My Workspace";
        }
        String cleaned = requested.trim();
        if (cleaned.length() > 100) {
            throw ApiException.badRequest("invalid_workspace", "Workspace name must be 1–100 characters.");
        }
        return cleaned;
    }

    private static String workspaceSlug(String name, String workspaceId) {
        String slug = name.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        if (slug.isEmpty()) {
            slug = "workspace";
        }
        return slug + "-" + workspaceId.substring(0, 6);
    }

    private record UserRow(String id, String email, String name, String passwordHash) {
    }

    public record UserView(String id, String email, String name) {
    }

    public record WorkspaceView(String id, String name, String slug, String role, OffsetDateTime createdAt) {
    }

    public record MemberView(String id, String email, String name, String role, OffsetDateTime createdAt) {
    }

    public record AuthResult(String token, UserView user, List<WorkspaceView> workspaces, String activeWorkspaceId) {
    }

    public record MeView(UserView user, List<WorkspaceView> workspaces) {
    }
}
