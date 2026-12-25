package dev.auctora.config;

import java.util.function.Supplier;

/** Request-scoped workspace identity used to populate PostgreSQL's {@code app.tenant_id} GUC. */
public final class TenantContext {
    private static final ThreadLocal<String> WORKSPACE = new ThreadLocal<>();

    private TenantContext() {
    }

    public static String current() {
        return WORKSPACE.get();
    }

    public static void set(String workspaceId) {
        if (workspaceId == null || workspaceId.isBlank()) {
            WORKSPACE.remove();
        } else {
            WORKSPACE.set(workspaceId);
        }
    }

    public static void clear() {
        WORKSPACE.remove();
    }

    /** Runs an operation with an explicit workspace scope, restoring the previous value. */
    public static void runWith(String workspaceId, Runnable action) {
        runWith(workspaceId, () -> {
            action.run();
            return null;
        });
    }

    public static <T> T runWith(String workspaceId, Supplier<T> action) {
        String previous = WORKSPACE.get();
        set(workspaceId);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                WORKSPACE.remove();
            } else {
                WORKSPACE.set(previous);
            }
        }
    }
}
