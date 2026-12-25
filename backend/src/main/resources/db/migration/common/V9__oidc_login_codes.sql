-- One-time codes bridging a browser OIDC/SSO login to Auctora's stateless human JWT.
-- Not workspace-scoped (no RLS policy); codes are SHA-256 hashed, single-use and expire in 60 seconds.
CREATE TABLE oidc_login_codes (
    code_hash VARCHAR(64) PRIMARY KEY,
    user_id VARCHAR(36) NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
