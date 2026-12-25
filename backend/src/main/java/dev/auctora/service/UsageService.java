package dev.auctora.service;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@Service
public class UsageService {
    private final JdbcClient jdbc;

    public UsageService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public LimitCheck checkLimits(String workspaceId, String agentId, PolicyService.PolicyRow policy,
                                  Map<String, Object> args) {
        UsageRow usage = todayUsage(workspaceId, agentId);
        if (usage.actionCount() >= policy.maxActionsPerDay()) {
            return new LimitCheck(false, "Daily action limit reached (" + policy.maxActionsPerDay() + " actions).");
        }
        double amount = extractAmount(args);
        if (policy.maxDailyAmount() > 0 && usage.amountSum() + amount > policy.maxDailyAmount()) {
            return new LimitCheck(false, "Daily amount limit exceeded (limit $" + trim(policy.maxDailyAmount())
                    + ", used $" + trim(usage.amountSum()) + ", requested $" + trim(amount) + ").");
        }
        return new LimitCheck(true, null);
    }

    public void record(String workspaceId, String agentId, Map<String, Object> args) {
        String day = today();
        double amount = extractAmount(args);
        int updated = jdbc.sql("""
                        UPDATE usage_counters SET action_count = action_count + 1, amount_sum = amount_sum + :amount
                        WHERE workspace_id = :ws AND agent_id = :agent AND usage_day = :day
                        """)
                .param("amount", amount)
                .param("ws", workspaceId)
                .param("agent", agentId)
                .param("day", day)
                .update();
        if (updated == 0) {
            try {
                jdbc.sql("""
                                INSERT INTO usage_counters (workspace_id, agent_id, usage_day, action_count, amount_sum)
                                VALUES (:ws, :agent, :day, 1, :amount)
                                """)
                        .param("ws", workspaceId)
                        .param("agent", agentId)
                        .param("day", day)
                        .param("amount", amount)
                        .update();
            } catch (DuplicateKeyException e) {
                jdbc.sql("""
                                UPDATE usage_counters SET action_count = action_count + 1, amount_sum = amount_sum + :amount
                                WHERE workspace_id = :ws AND agent_id = :agent AND usage_day = :day
                                """)
                        .param("amount", amount)
                        .param("ws", workspaceId)
                        .param("agent", agentId)
                        .param("day", day)
                        .update();
            }
        }
    }

    public UsageRow todayUsage(String workspaceId, String agentId) {
        return jdbc.sql("""
                        SELECT action_count, amount_sum FROM usage_counters
                        WHERE workspace_id = :ws AND agent_id = :agent AND usage_day = :day
                        """)
                .param("ws", workspaceId)
                .param("agent", agentId)
                .param("day", today())
                .query((rs, rowNum) -> new UsageRow(rs.getInt("action_count"), rs.getDouble("amount_sum")))
                .optional()
                .orElse(new UsageRow(0, 0));
    }

    public Map<String, Object> workspaceToday(String workspaceId) {
        Map<String, Object> out = new LinkedHashMap<>();
        Integer actions = jdbc.sql("SELECT COALESCE(SUM(action_count), 0) FROM usage_counters WHERE workspace_id = :ws AND usage_day = :day")
                .param("ws", workspaceId)
                .param("day", today())
                .query(Integer.class)
                .single();
        Double amount = jdbc.sql("SELECT COALESCE(SUM(amount_sum), 0) FROM usage_counters WHERE workspace_id = :ws AND usage_day = :day")
                .param("ws", workspaceId)
                .param("day", today())
                .query(Double.class)
                .single();
        out.put("actionsToday", actions == null ? 0 : actions);
        out.put("amountToday", amount == null ? 0.0 : amount);
        out.put("day", today());
        return out;
    }

    public Optional<Double> extractAmountOptional(Map<String, Object> args) {
        if (args == null) {
            return Optional.empty();
        }
        Object value = args.get("amount");
        if (value instanceof Number n) {
            return Optional.of(n.doubleValue());
        }
        if (value instanceof String s) {
            try {
                return Optional.of(Double.parseDouble(s.trim()));
            } catch (NumberFormatException ignored) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private double extractAmount(Map<String, Object> args) {
        return extractAmountOptional(args).orElse(0.0);
    }

    private static String today() {
        return LocalDate.now(ZoneOffset.UTC).toString();
    }

    private static String trim(double d) {
        if (d == Math.rint(d)) {
            return String.valueOf((long) d);
        }
        return String.format("%.2f", d);
    }

    public record LimitCheck(boolean ok, String message) {
    }

    public record UsageRow(int actionCount, double amountSum) {
    }
}
