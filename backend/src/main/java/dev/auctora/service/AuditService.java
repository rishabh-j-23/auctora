package dev.auctora.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.ApiException;
import dev.auctora.common.Ids;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class AuditService {
    public static final String GENESIS_HASH = "0".repeat(64);

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final EventBus eventBus;

    public AuditService(JdbcClient jdbc, ObjectMapper mapper, EventBus eventBus) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.eventBus = eventBus;
    }

    /**
     * Appends an event to the workspace's hash chain. The workspace row is locked to serialize
     * sequence allocation within the current transaction.
     */
    @Transactional
    public String log(String workspaceId, String type, Map<String, Object> payload) {
        jdbc.sql("SELECT id FROM workspaces WHERE id = :id FOR UPDATE")
                .param("id", workspaceId)
                .query(String.class)
                .optional()
                .orElseThrow(() -> ApiException.notFound("workspace_not_found", "Workspace not found."));

        Optional<LastEvent> last = jdbc.sql("SELECT seq, hash FROM audit_events WHERE workspace_id = :ws ORDER BY seq DESC LIMIT 1")
                .param("ws", workspaceId)
                .query((rs, rowNum) -> new LastEvent(rs.getLong("seq"), rs.getString("hash")))
                .optional();

        long seq = last.map(l -> l.seq() + 1).orElse(1L);
        String prevHash = last.map(LastEvent::hash).orElse(GENESIS_HASH);
        OffsetDateTime now = Ids.now();
        String payloadJson = toJson(payload == null ? Map.of() : payload);
        String hash = computeHash(prevHash, workspaceId, seq, type, now, payloadJson);
        String id = Ids.uuid();

        jdbc.sql("""
                        INSERT INTO audit_events (id, workspace_id, seq, type, occurred_at, payload, prev_hash, hash)
                        VALUES (:id, :ws, :seq, :type, :at, :payload, :prev, :hash)
                        """)
                .param("id", id)
                .param("ws", workspaceId)
                .param("seq", seq)
                .param("type", type)
                .param("at", now)
                .param("payload", payloadJson)
                .param("prev", prevHash)
                .param("hash", hash)
                .update();
        eventBus.publishAfterCommit(workspaceId, "audit.appended", Map.of("type", type, "id", id, "seq", seq));
        return id;
    }

    public List<AuditEventView> list(String workspaceId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return jdbc.sql("""
                        SELECT id, seq, type, occurred_at, payload, prev_hash, hash
                        FROM audit_events WHERE workspace_id = :ws ORDER BY seq DESC LIMIT :limit
                        """)
                .param("ws", workspaceId)
                .param("limit", safeLimit)
                .query((rs, rowNum) -> mapRow(rs))
                .list();
    }

    public List<AuditEventView> listAllAscending(String workspaceId) {
        return jdbc.sql("""
                        SELECT id, seq, type, occurred_at, payload, prev_hash, hash
                        FROM audit_events WHERE workspace_id = :ws ORDER BY seq ASC
                        """)
                .param("ws", workspaceId)
                .query((rs, rowNum) -> mapRow(rs))
                .list();
    }

    public AuditEventView get(String workspaceId, String id) {
        return jdbc.sql("""
                        SELECT id, seq, type, occurred_at, payload, prev_hash, hash
                        FROM audit_events WHERE workspace_id = :ws AND id = :id
                        """)
                .param("ws", workspaceId)
                .param("id", id)
                .query((rs, rowNum) -> mapRow(rs))
                .optional()
                .orElseThrow(() -> ApiException.notFound("audit_event_not_found", "Audit event not found."));
    }

    public VerifyResult verify(String workspaceId) {
        List<AuditEventView> events = listAllAscending(workspaceId);
        String prev = GENESIS_HASH;
        long expectedSeq = 1;
        for (AuditEventView e : events) {
            if (e.seq() != expectedSeq) {
                return new VerifyResult(false, events.size(), e.seq(), prev,
                        "Sequence gap: expected " + expectedSeq + " but found " + e.seq() + ".");
            }
            if (!prev.equals(e.prevHash())) {
                return new VerifyResult(false, events.size(), e.seq(), prev,
                        "Broken link at event #" + e.seq() + ": prev_hash does not match the previous event.");
            }
            String payloadJson;
            try {
                payloadJson = mapper.writeValueAsString(e.payload());
            } catch (JsonProcessingException ex) {
                throw new IllegalStateException(ex);
            }
            // The exact stored JSON text is needed for the hash; re-read the raw payload for this check.
            String storedPayload = jdbc.sql("SELECT payload FROM audit_events WHERE workspace_id = :ws AND id = :id")
                    .param("ws", workspaceId)
                    .param("id", e.id())
                    .query(String.class)
                    .single();
            String expected = computeHash(prev, workspaceId, e.seq(), e.type(), e.occurredAt(), storedPayload);
            if (!expected.equals(e.hash())) {
                return new VerifyResult(false, events.size(), e.seq(), prev,
                        "Hash mismatch at event #" + e.seq() + ". The audit trail has been modified.");
            }
            prev = e.hash();
            expectedSeq++;
        }
        return new VerifyResult(true, events.size(), null, prev, "All " + events.size() + " events verified.");
    }

    public String exportJsonl(String workspaceId) {
        List<AuditEventView> events = listAllAscending(workspaceId);
        StringBuilder sb = new StringBuilder();
        for (AuditEventView e : events) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("id", e.id());
            line.put("seq", e.seq());
            line.put("type", e.type());
            line.put("occurredAt", e.occurredAt().toString());
            line.put("payload", e.payload());
            line.put("prevHash", e.prevHash());
            line.put("hash", e.hash());
            sb.append(toJson(line)).append('\n');
        }
        return sb.toString();
    }

    public String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize JSON", e);
        }
    }

    private String computeHash(String prevHash, String workspaceId, long seq, String type, OffsetDateTime occurredAt,
                               String payloadJson) {
        String input = prevHash + "|" + workspaceId + "|" + seq + "|" + type + "|"
                + occurredAt.toInstant().toEpochMilli() + "|" + payloadJson;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private AuditEventView mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        String payload = rs.getString("payload");
        JsonNode node;
        try {
            node = mapper.readTree(payload);
        } catch (JsonProcessingException e) {
            node = mapper.createObjectNode().put("raw", payload);
        }
        return new AuditEventView(
                rs.getString("id"),
                rs.getLong("seq"),
                rs.getString("type"),
                rs.getObject("occurred_at", OffsetDateTime.class),
                node,
                rs.getString("prev_hash"),
                rs.getString("hash"));
    }

    private record LastEvent(long seq, String hash) {
    }

    public record AuditEventView(String id, long seq, String type, OffsetDateTime occurredAt, JsonNode payload,
                                 String prevHash, String hash) {
    }

    public record VerifyResult(boolean valid, int count, Long firstInvalidSeq, String headHash, String message) {
    }
}
