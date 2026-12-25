-- OWNER-managed OIDC/SSO settings (M4.5). Global config, no workspace_id; no RLS policy.
CREATE TABLE oidc_settings (
    id VARCHAR(36) PRIMARY KEY,
    config TEXT NOT NULL,
    updated_by VARCHAR(36),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
