-- Dashboard-managed OAuth provider configuration (M4.3), OWNER-only.
-- Global singleton-style config (no workspace_id): runtime auctora_app role has table grants, no RLS policy.
CREATE TABLE oauth_providers (
    name VARCHAR(40) PRIMARY KEY,
    client_id VARCHAR(255) NOT NULL,
    secret_ciphertext TEXT NOT NULL,
    scopes VARCHAR(500) NOT NULL DEFAULT '',
    authorize_url VARCHAR(500) NOT NULL,
    token_url VARCHAR(500) NOT NULL,
    user_info_url VARCHAR(500) NOT NULL DEFAULT '',
    revoke_url VARCHAR(500) NOT NULL DEFAULT '',
    api_base_url VARCHAR(500) NOT NULL DEFAULT '',
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
