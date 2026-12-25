package dev.auctora.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Per-workspace server-sent events. Emitters are kept in memory, which is sufficient for the
 * single-instance alpha; swap for Redis pub/sub when scaling horizontally.
 */
@Service
public class EventBus {
    private static final Logger log = LoggerFactory.getLogger(EventBus.class);
    private static final long TIMEOUT_MS = 30 * 60 * 1000L;

    private final Map<String, CopyOnWriteArrayList<SseEmitter>> subscribers = new java.util.concurrent.ConcurrentHashMap<>();
    private final ObjectMapper mapper;

    public EventBus(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public SseEmitter subscribe(String workspaceId) {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        CopyOnWriteArrayList<SseEmitter> list = subscribers.computeIfAbsent(workspaceId, id -> new CopyOnWriteArrayList<>());
        list.add(emitter);
        Runnable cleanup = () -> list.remove(emitter);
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

    public void publish(String workspaceId, String event, Object payload) {
        List<SseEmitter> list = subscribers.get(workspaceId);
        if (list == null || list.isEmpty()) {
            return;
        }
        String json;
        try {
            json = mapper.writeValueAsString(payload);
        } catch (Exception e) {
            log.warn("Could not serialize SSE payload for {}", event, e);
            return;
        }
        for (SseEmitter emitter : list) {
            try {
                emitter.send(SseEmitter.event().name(event).data(json));
            } catch (Exception e) {
                list.remove(emitter);
            }
        }
    }
}
