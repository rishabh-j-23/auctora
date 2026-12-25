-- Singleton instance configuration editable from the dashboard Settings page.
-- Deliberately NOT row-level secured: it has no workspace_id and is read by every tenant's
-- request path (runtime role auctora_app has table grants but no RLS policy here).
CREATE TABLE instance_settings (
    id VARCHAR(36) PRIMARY KEY,
    config TEXT NOT NULL,
    updated_by VARCHAR(36),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
