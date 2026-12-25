package dev.auctora.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.Ids;
import dev.auctora.config.AppProperties;
import dev.auctora.config.InstanceSettingsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pushes signed NDJSON batches of audit events to an optional external SIEM / WORM endpoint.
 * Cursors are in-memory (single-JVM M2); on restart the exporter replays from sequence 1 so an
 * offsite sink with seq-based deduplication can reconstruct the full trail.
 */
@Service
public class AuditExportService {
    private static final Logger log = LoggerFactory.getLogger(AuditExportService.class);
    public static final String SIGNATURE_CONTEXT = "audit-export-v1";

    private final JdbcClient jdbc;
    private final InstanceSettingsService settings;
    private final CryptoService crypto;
    private final RestClient http;
    private final ConcurrentHashMap<String, Long> cursors = new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public AuditExportService(JdbcClient jdbc, InstanceSettingsService settings, CryptoService crypto) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.crypto = crypto;
        this.http = RestClient.builder().build();
    }

    /** Compatibility constructor for direct/test instantiation with environment defaults. */
    public AuditExportService(JdbcClient jdbc, AppProperties properties, CryptoService crypto) {
        this(jdbc, new InstanceSettingsService(jdbc, new ObjectMapper(), properties), crypto);
    }

    private AppProperties.AuditExport exportConfig() {
        InstanceSettingsService.Config c = settings.get();
        AppProperties.AuditExport out = new AppProperties.AuditExport();
        out.setUrl(c.auditExportUrl());
        out.setSecret(c.auditExportSecret());
        out.setIntervalSeconds(c.auditExportIntervalSeconds());
        out.setInitialDelaySeconds(c.auditExportInitialDelaySeconds());
        out.setBatchSize(c.auditExportBatchSize());
        return out;
    }

    @Scheduled(fixedDelayString = "${auctora.audit-export.interval-seconds:300}000",
            initialDelayString = "${auctora.audit-export.initial-delay-seconds:60}000")
    public void exportPending() {
        AppProperties.AuditExport config = exportConfig();
        if (config.getUrl() == null || config.getUrl().isBlank()) {
            return;
        }
        List<String> workspaces = jdbc.sql("SELECT DISTINCT workspace_id FROM audit_events ORDER BY workspace_id")
                .query(String.class).list();
        for (String workspaceId : workspaces) {
            try {
                exportWorkspace(workspaceId);
            } catch (Exception ex) {
                // Keep the cursor unchanged so the next interval retries the same batch.
                log.warn("Audit export to {} failed for workspace {}", config.getUrl(), workspaceId, ex);
            }
        }
    }

    /** Exports one batch for a workspace; returns the number of events delivered. */
    public int exportWorkspace(String workspaceId) {
        AppProperties.AuditExport config = exportConfig();
        if (config.getUrl() == null || config.getUrl().isBlank()) {
            return 0;
        }
        long after = cursors.getOrDefault(workspaceId, 0L);
        int batchSize = Math.max(1, Math.min(config.getBatchSize(), 1000));
        List<Row> rows = jdbc.sql("""
                        SELECT seq, type, occurred_at, payload, prev_hash, hash
                        FROM audit_events
                        WHERE workspace_id = :ws AND seq > :after
                        ORDER BY seq ASC LIMIT :limit
                        """)
                .param("ws", workspaceId)
                .param("after", after)
                .param("limit", batchSize)
                .query((rs, rowNum) -> new Row(
                        rs.getLong("seq"),
                        rs.getString("type"),
                        rs.getObject("occurred_at", OffsetDateTime.class),
                        rs.getString("payload"),
                        rs.getString("prev_hash"),
                        rs.getString("hash")))
                .list();
        if (rows.isEmpty()) {
            return 0;
        }
        StringBuilder body = new StringBuilder();
        for (Row row : rows) {
            body.append("{\"workspaceId\":\"").append(escape(workspaceId))
                    .append("\",\"seq\":").append(row.seq())
                    .append(",\"type\":\"").append(escape(row.type()))
                    .append("\",\"occurredAt\":\"").append(row.occurredAt())
                    .append("\",\"payload\":").append(row.payload())
                    .append(",\"prevHash\":\"").append(row.prevHash())
                    .append("\",\"hash\":\"").append(row.hash())
                    .append("\"}\n");
        }
        long firstSeq = rows.get(0).seq();
        long lastSeq = rows.get(rows.size() - 1).seq();
        String signature = sign(config, workspaceId, firstSeq, lastSeq, body.toString());
        String timestamp = Ids.now().toString();

        http.post().uri(config.getUrl())
                .contentType(MediaType.parseMediaType("application/x-ndjson"))
                .header("X-Auctora-Workspace-Id", workspaceId)
                .header("X-Auctora-Sequence-Range", firstSeq + "-" + lastSeq)
                .header("X-Auctora-Timestamp", timestamp)
                .header("X-Auctora-Signature", "sha256=" + signature)
                .body(body.toString())
                .retrieve()
                .toBodilessEntity();

        cursors.put(workspaceId, lastSeq);
        return rows.size();
    }

    private String sign(AppProperties.AuditExport config, String workspaceId, long firstSeq, long lastSeq, String body) {
        String canonical = "auctora-audit-export-v1|" + workspaceId + "|" + firstSeq + "|" + lastSeq + "|" + body;
        return (config.getSecret() == null || config.getSecret().isBlank())
                ? crypto.sign(SIGNATURE_CONTEXT, canonical)
                : crypto.signWithSecret(config.getSecret(), canonical);
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private record Row(long seq, String type, OffsetDateTime occurredAt, String payload,
                       String prevHash, String hash) {
    }
}
