package dev.auctora.service;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class DashboardService {
    private final JdbcClient jdbc;
    private final PolicyService policyService;
    private final UsageService usageService;
    private final AuditService auditService;
    private final ApprovalService approvalService;
    private final LlmService llmService;

    public DashboardService(JdbcClient jdbc, PolicyService policyService, UsageService usageService,
                            AuditService auditService, ApprovalService approvalService, LlmService llmService) {
        this.jdbc = jdbc;
        this.policyService = policyService;
        this.usageService = usageService;
        this.auditService = auditService;
        this.approvalService = approvalService;
        this.llmService = llmService;
    }

    public Map<String, Object> overview(String workspaceId) {
        approvalService.expireStale(workspaceId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("agentsTotal", count("SELECT COUNT(*) FROM agents WHERE workspace_id = :ws", workspaceId));
        out.put("agentsActive", count("SELECT COUNT(*) FROM agents WHERE workspace_id = :ws AND status = 'ACTIVE'", workspaceId));
        out.put("pendingApprovals", count("SELECT COUNT(*) FROM approval_requests WHERE workspace_id = :ws AND status = 'PENDING'", workspaceId));
        out.put("toolsEnabled", count("SELECT COUNT(*) FROM tools WHERE workspace_id = :ws AND enabled = TRUE", workspaceId));
        out.put("auditEvents", count("SELECT COUNT(*) FROM audit_events WHERE workspace_id = :ws", workspaceId));
        out.put("llmConfigured", llmService.isConfigured(workspaceId));
        out.put("usage", usageService.workspaceToday(workspaceId));

        Map<String, Object> policy = new LinkedHashMap<>();
        policyService.active(workspaceId).ifPresentOrElse(p -> {
            policy.put("id", p.id());
            policy.put("name", p.name());
            policy.put("version", p.version());
            policy.put("requireIntentCheck", p.requireIntentCheck());
            policy.put("maxActionsPerDay", p.maxActionsPerDay());
            policy.put("maxDailyAmount", p.maxDailyAmount());
            policy.put("ruleCount", p.rules().size());
        }, () -> policy.put("missing", true));
        out.put("policy", policy);

        List<Map<String, Object>> recent = new ArrayList<>();
        for (AuditService.AuditEventView e : auditService.list(workspaceId, 8)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", e.id());
            item.put("seq", e.seq());
            item.put("type", e.type());
            item.put("occurredAt", e.occurredAt());
            item.put("payload", e.payload());
            recent.add(item);
        }
        out.put("recentEvents", recent);

        Map<String, Object> workspace = jdbc.sql("SELECT id, name, slug, created_at FROM workspaces WHERE id = :ws")
                .param("ws", workspaceId)
                .query((rs, rowNum) -> {
                    Map<String, Object> w = new LinkedHashMap<>();
                    w.put("id", rs.getString("id"));
                    w.put("name", rs.getString("name"));
                    w.put("slug", rs.getString("slug"));
                    w.put("createdAt", rs.getObject("created_at", OffsetDateTime.class));
                    return w;
                })
                .optional()
                .orElse(null);
        out.put("workspace", workspace);
        return out;
    }

    private int count(String sql, String workspaceId) {
        Integer value = jdbc.sql(sql).param("ws", workspaceId).query(Integer.class).single();
        return value == null ? 0 : value;
    }
}
