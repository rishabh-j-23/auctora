package dev.auctora.service;

import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class CredentialService {
    private final JdbcClient jdbc;
    private final CryptoService crypto;
    private final AuditService audit;

    public CredentialService(JdbcClient jdbc, CryptoService crypto, AuditService audit) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.audit = audit;
    }

    public CredentialView create(String workspaceId, String name, String kind, String value) {
        if (name == null || name.isBlank()) {
            throw ApiException.badRequest("invalid_credential", "Credential name is required.");
        }
        if (value == null || value.isBlank()) {
            throw ApiException.badRequest("invalid_credential", "Credential value is required.");
        }
        String id = Ids.uuid();
        OffsetDateTime now = Ids.now();
        String context = context(workspaceId, id);
        String ciphertext = crypto.encrypt(context, value);
        String safeKind = (kind == null || kind.isBlank()) ? "API_KEY" : kind.trim().toUpperCase();
        if (!List.of("API_KEY", "OAUTH2", "BEARER").contains(safeKind)) {
            throw ApiException.badRequest("invalid_credential", "Unsupported credential kind.");
        }
        jdbc.sql("""
                        INSERT INTO credentials (id, workspace_id, name, kind, ciphertext, hint, created_at)
                        VALUES (:id, :ws, :name, :kind, :cipher, :hint, :at)
                        """)
                .param("id", id)
                .param("ws", workspaceId)
                .param("name", name.trim())
                .param("kind", safeKind)
                .param("cipher", ciphertext)
                .param("hint", hint(value))
                .param("at", now)
                .update();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("credentialId", id);
        payload.put("name", name.trim());
        payload.put("kind", safeKind);
        audit.log(workspaceId, "credential.created", payload);
        return new CredentialView(id, name.trim(), safeKind, hint(value), now, null);
    }

    public List<CredentialView> list(String workspaceId) {
        return jdbc.sql("""
                        SELECT id, name, kind, hint, created_at, rotated_at
                        FROM credentials WHERE workspace_id = :ws ORDER BY created_at ASC
                        """)
                .param("ws", workspaceId)
                .query((rs, rowNum) -> new CredentialView(
                        rs.getString("id"),
                        rs.getString("name"),
                        rs.getString("kind"),
                        rs.getString("hint"),
                        rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("rotated_at", OffsetDateTime.class)))
                .list();
    }

    public void delete(String workspaceId, String credentialId) {
        CredentialRow row = getRow(workspaceId, credentialId);
        // Prevent deleting a credential still mapped to a tool.
        Integer mapped = jdbc.sql("SELECT COUNT(*) FROM tools WHERE workspace_id = :ws AND credential_id = :id")
                .param("ws", workspaceId)
                .param("id", credentialId)
                .query(Integer.class)
                .single();
        if (mapped != null && mapped > 0) {
            throw ApiException.conflict("credential_in_use", "Credential is mapped to a tool. Unmap it first.");
        }
        jdbc.sql("DELETE FROM credentials WHERE workspace_id = :ws AND id = :id")
                .param("ws", workspaceId)
                .param("id", credentialId)
                .update();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("credentialId", credentialId);
        payload.put("name", row.name());
        audit.log(workspaceId, "credential.deleted", payload);
    }

    /**
     * Decrypts a credential. Only the broker / tool executor calls this, immediately before egress.
     */
    public String resolve(String workspaceId, String credentialId) {
        if (credentialId == null) {
            return null;
        }
        CredentialRow row = getRow(workspaceId, credentialId);
        return crypto.decrypt(context(workspaceId, row.id()), row.ciphertext());
    }

    /** Encrypts a secret under this credential's derived key (used for OAuth token rotation). */
    public String encrypt(String workspaceId, String credentialId, String plaintext) {
        return crypto.encrypt(context(workspaceId, credentialId), plaintext);
    }

    /** Decrypts ciphertext under this credential's derived key. */
    public String decrypt(String workspaceId, String credentialId, String ciphertext) {
        return crypto.decrypt(context(workspaceId, credentialId), ciphertext);
    }

    /** Rotates stored ciphertext in place without auditing secret values. */
    public void updateCiphertext(String workspaceId, String credentialId, String ciphertext, String hint) {
        jdbc.sql("UPDATE credentials SET ciphertext = :cipher, hint = :hint, rotated_at = :at "
                        + "WHERE workspace_id = :ws AND id = :id")
                .param("cipher", ciphertext)
                .param("hint", hint)
                .param("at", Ids.now())
                .param("ws", workspaceId)
                .param("id", credentialId)
                .update();
    }

    public String createSeedCredential(String workspaceId, String name, String kind, String value) {
        String id = Ids.uuid();
        OffsetDateTime now = Ids.now();
        jdbc.sql("""
                        INSERT INTO credentials (id, workspace_id, name, kind, ciphertext, hint, created_at)
                        VALUES (:id, :ws, :name, :kind, :cipher, :hint, :at)
                        """)
                .param("id", id)
                .param("ws", workspaceId)
                .param("name", name)
                .param("kind", kind)
                .param("cipher", crypto.encrypt(context(workspaceId, id), value))
                .param("hint", hint(value))
                .param("at", now)
                .update();
        return id;
    }

    private CredentialRow getRow(String workspaceId, String credentialId) {
        return jdbc.sql("""
                        SELECT id, name, kind, ciphertext FROM credentials
                        WHERE workspace_id = :ws AND id = :id
                        """)
                .param("ws", workspaceId)
                .param("id", credentialId)
                .query((rs, rowNum) -> new CredentialRow(
                        rs.getString("id"),
                        rs.getString("name"),
                        rs.getString("kind"),
                        rs.getString("ciphertext")))
                .optional()
                .orElseThrow(() -> ApiException.notFound("credential_not_found", "Credential not found."));
    }

    private String context(String workspaceId, String credentialId) {
        return "cred:" + workspaceId + ":" + credentialId;
    }

    private String hint(String value) {
        String v = value == null ? "" : value;
        if (v.length() <= 4) {
            return "••••";
        }
        return "••••" + v.substring(v.length() - 4);
    }

    private record CredentialRow(String id, String name, String kind, String ciphertext) {
    }

    public record CredentialView(String id, String name, String kind, String hint, OffsetDateTime createdAt,
                                 OffsetDateTime rotatedAt) {
    }
}
