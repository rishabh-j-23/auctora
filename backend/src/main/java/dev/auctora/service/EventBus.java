package dev.auctora.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.auctora.common.Ids;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Cross-replica server-sent events backed by the {@code workspace_events} table.
 * Any instance publishes events to PostgreSQL; each instance polls for its local SSE subscribers
 * (default 500 ms), so browsers connected to any replica receive the same events.
 */
@Service
public class EventBus {
    private static final Logger log = LoggerFactory.getLogger(EventBus.class);
    private static final long TIMEOUT_MS = 30 * 60 * 1000L;

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final Map<String, CopyOnWriteArrayList<SseEmitter>> subscribers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> cursors = new ConcurrentHashMap<>();
    private final AtomicLong polls = new AtomicLong();

    public EventBus(@Qualifier("bootstrapJdbcClient") JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public SseEmitter subscribe(String workspaceId) {
        cursors.computeIfAbsent(workspaceId, this::lastId);
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        CopyOnWriteArrayList<SseEmitter> list = subscribers.computeIfAbsent(workspaceId, id -> new CopyOnWriteArrayList<>());
        list.add(emitter);
        Runnable cleanup = () -> {
            list.remove(emitter);
            if (list.isEmpty()) cursors.remove(workspaceId);
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());
        try {
            emitter.send(SseEmitter.event().name("ready").data("{\"connected\":true}"));
        } catch (IOException e) {
            cleanup.run();
        }
        return emitter;
    }

    /** Publishes after the surrounding transaction commits, or immediately when none is active. */
    public void publishAfterCommit(String workspaceId, String event, Object payload) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publish(workspaceId, event, payload);
                }
            });
        } else {
            publish(workspaceId, event, payload);
        }
    }

    /** Persists an event for every replica's poller to deliver to its local subscribers. */
    public void publish(String workspaceId, String event, Object payload) {
        try {
            jdbc.sql("""
                            INSERT INTO workspace_events (workspace_id, event, payload, created_at)
                            VALUES (:ws, :event, :payload, :at)
                            """)
                    .param("ws", workspaceId)
                    .param("event", event)
                    .param("payload", mapper.writeValueAsString(payload))
                    .param("at", Ids.now())
                    .update();
        } catch (Exception e) {
            log.warn("Could not publish SSE event {} for workspace {}", event, workspaceId, e);
        }
    }

    @Scheduled(fixedDelayString = "${auctora.events.poll-interval-ms:500}")
    public void poll() {
        for (String workspaceId : subscribers.keySet()) {
            long last = cursors.getOrDefault(workspaceId, 0L);
            List<EventRow> rows = jdbc.sql("""
                            SELECT id, event, payload FROM workspace_events
                            WHERE workspace_id = :ws AND id > :last ORDER BY id ASC LIMIT 100
                            """)
                    .param("ws", workspaceId)
                    .param("last", last)
                    .query((rs, rowNum) -> new EventRow(rs.getLong("id"), rs.getString("event"), rs.getString("payload")))
                    .list();
            for (EventRow row : rows) {
                cursors.put(workspaceId, row.id());
                deliver(workspaceId, row.event(), row.payload());
            }
        }
        if (polls.incrementAndGet() % 7200 == 0) {
            jdbc.sql("DELETE FROM workspace_events WHERE created_at < :cutoff")
                    .param("cutoff", Ids.now().minusHours(1))
                    .update();
        }
    }

    private long lastId(String workspaceId) {
        Long value = jdbc.sql("SELECT COALESCE(MAX(id), 0) FROM workspace_events WHERE workspace_id = :ws")
                .param("ws", workspaceId).query(Long.class).single();
        return value == null ? 0L : value;
    }

    private void deliver(String workspaceId, String event, String json) {
        List<SseEmitter> list = subscribers.get(workspaceId);
        if (list == null || list.isEmpty()) return;
        for (SseEmitter emitter : list) {
            try {
                emitter.send(SseEmitter.event().name(event).data(json));
            } catch (Exception e) {
                list.remove(emitter);
            }
        }
    }

    private record EventRow(long id, String event, String payload) {
    }
}
