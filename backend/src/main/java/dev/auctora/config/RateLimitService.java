package dev.auctora.config;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Iterator;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory fixed-window rate limiter keyed by bucket and client identity.
 * Suitable for a single JVM; behind multiple replicas the reverse proxy should enforce the
 * same limits globally (see docs/roadmap.md M2).
 */
@Component
public class RateLimitService {
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong checks = new java.util.concurrent.atomic.AtomicLong();

    public record Decision(boolean allowed, int limit, int remaining, long retryAfterSeconds) {
    }

    public Decision check(String key, int limit, Duration window) {
        if (limit <= 0) {
            return new Decision(false, 0, 0, Math.max(1L, window.toSeconds()));
        }
        long now = System.currentTimeMillis();
        if ((checks.incrementAndGet() & 1023L) == 0L) {
            evictExpired(now);
        }
        long windowMillis = Math.max(1000L, window.toMillis());
        Window state = windows.compute(key, (ignored, current) -> {
            if (current == null || now >= current.resetAtMillis()) {
                return new Window(now + windowMillis, 1);
            }
            if (current.count() >= limit) {
                // Mark the window as over limit so `count <= limit` evaluates false below.
                return new Window(current.resetAtMillis(), limit + 1);
            }
            return new Window(current.resetAtMillis(), current.count() + 1);
        });
        boolean allowed = state.count() <= limit;
        long retryAfter = Math.max(1L, (state.resetAtMillis() - now + 999L) / 1000L);
        return new Decision(allowed, limit, Math.max(0, limit - state.count()), retryAfter);
    }

    /** Bounded cleanup so long-running processes do not accumulate stale client keys. */
    private void evictExpired(long now) {
        if (windows.size() < 10_000) {
            return;
        }
        Iterator<String> keys = windows.keySet().iterator();
        while (keys.hasNext()) {
            String key = keys.next();
            Window state = windows.get(key);
            if (state != null && now >= state.resetAtMillis()) {
                windows.remove(key, state);
            }
        }
    }

    private record Window(long resetAtMillis, int count) {
    }
}
