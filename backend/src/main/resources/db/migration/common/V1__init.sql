CREATE TABLE users (
    id VARCHAR(36) PRIMARY KEY,
    email VARCHAR(255) NOT NULL UNIQUE,
    name VARCHAR(120) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE workspaces (
    id VARCHAR(36) PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    slug VARCHAR(160) NOT NULL,
    owner_user_id VARCHAR(36) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE memberships (
    workspace_id VARCHAR(36) NOT NULL,
    user_id VARCHAR(36) NOT NULL,
    role VARCHAR(20) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (workspace_id, user_id)
);

CREATE TABLE agents (
    id VARCHAR(36) PRIMARY KEY,
    workspace_id VARCHAR(36) NOT NULL,
    name VARCHAR(140) NOT NULL,
    description VARCHAR(500) NOT NULL DEFAULT '',
    owner_user_id VARCHAR(36) NOT NULL,
    status VARCHAR(20) NOT NULL,
    client_id VARCHAR(80) NOT NULL UNIQUE,
    secret_hash VARCHAR(128) NOT NULL,
    secret_prefix VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_agents_workspace ON agents(workspace_id);

CREATE TABLE credentials (
    id VARCHAR(36) PRIMARY KEY,
    workspace_id VARCHAR(36) NOT NULL,
    name VARCHAR(140) NOT NULL,
    kind VARCHAR(30) NOT NULL,
    ciphertext TEXT NOT NULL,
    hint VARCHAR(40) NOT NULL DEFAULT '',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    rotated_at TIMESTAMP WITH TIME ZONE
);
CREATE INDEX idx_credentials_workspace ON credentials(workspace_id);

CREATE TABLE tools (
    id VARCHAR(36) PRIMARY KEY,
    workspace_id VARCHAR(36) NOT NULL,
    name VARCHAR(120) NOT NULL,
    title VARCHAR(160) NOT NULL,
    description VARCHAR(1200) NOT NULL,
    category VARCHAR(20) NOT NULL,
    risk_level VARCHAR(20) NOT NULL,
    input_schema TEXT NOT NULL,
    credential_id VARCHAR(36),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    builtin BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_tools_workspace_name UNIQUE (workspace_id, name)
);
CREATE INDEX idx_tools_workspace ON tools(workspace_id);

CREATE TABLE policies (
    id VARCHAR(36) PRIMARY KEY,
    workspace_id VARCHAR(36) NOT NULL,
    name VARCHAR(160) NOT NULL,
    version INT NOT NULL,
    active BOOLEAN NOT NULL DEFAULT FALSE,
    require_intent_check BOOLEAN NOT NULL DEFAULT FALSE,
    max_actions_per_day INT NOT NULL DEFAULT 500,
    max_daily_amount DOUBLE PRECISION NOT NULL DEFAULT 1000,
    rules TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_by VARCHAR(36) NOT NULL
);
CREATE INDEX idx_policies_workspace ON policies(workspace_id);

CREATE TABLE agent_policies (
    agent_id VARCHAR(36) PRIMARY KEY,
    workspace_id VARCHAR(36) NOT NULL,
    policy_id VARCHAR(36) NOT NULL
);

CREATE TABLE intents (
    id VARCHAR(36) PRIMARY KEY,
    workspace_id VARCHAR(36) NOT NULL,
    user_id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    text TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE token_families (
    id VARCHAR(36) PRIMARY KEY,
    workspace_id VARCHAR(36) NOT NULL,
    root_user_id VARCHAR(36) NOT NULL,
    root_agent_id VARCHAR(36) NOT NULL,
    status VARCHAR(20) NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE issued_tokens (
    jti VARCHAR(36) PRIMARY KEY,
    family_id VARCHAR(36) NOT NULL,
    workspace_id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    subject_user_id VARCHAR(36) NOT NULL,
    intent_id VARCHAR(36),
    parent_jti VARCHAR(36),
    depth INT NOT NULL DEFAULT 1,
    status VARCHAR(20) NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE
);
CREATE INDEX idx_issued_tokens_agent ON issued_tokens(agent_id);
CREATE INDEX idx_issued_tokens_family ON issued_tokens(family_id);

CREATE TABLE approval_requests (
    id VARCHAR(36) PRIMARY KEY,
    workspace_id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    tool_id VARCHAR(36) NOT NULL,
    tool_name VARCHAR(120) NOT NULL,
    args_json TEXT NOT NULL,
    action_hash VARCHAR(64) NOT NULL,
    title VARCHAR(300) NOT NULL,
    reason TEXT NOT NULL,
    intent_text TEXT,
    intent_verdict VARCHAR(30),
    intent_reason TEXT,
    policy_id VARCHAR(36) NOT NULL,
    token_jti VARCHAR(36) NOT NULL,
    status VARCHAR(20) NOT NULL,
    requested_by VARCHAR(36) NOT NULL,
    decided_by VARCHAR(36),
    decided_at TIMESTAMP WITH TIME ZONE,
    decision_note VARCHAR(600),
    result_json TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_approvals_workspace_status ON approval_requests(workspace_id, status);

CREATE TABLE audit_events (
    id VARCHAR(36) PRIMARY KEY,
    workspace_id VARCHAR(36) NOT NULL,
    seq BIGINT NOT NULL,
    type VARCHAR(80) NOT NULL,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    payload TEXT NOT NULL,
    prev_hash VARCHAR(64) NOT NULL,
    hash VARCHAR(64) NOT NULL,
    CONSTRAINT uq_audit_workspace_seq UNIQUE (workspace_id, seq)
);

CREATE TABLE ai_runs (
    id VARCHAR(36) PRIMARY KEY,
    workspace_id VARCHAR(36) NOT NULL,
    kind VARCHAR(30) NOT NULL,
    provider VARCHAR(40),
    model VARCHAR(160),
    verdict VARCHAR(30),
    confidence DOUBLE PRECISION,
    reason TEXT,
    latency_ms INT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE llm_settings (
    workspace_id VARCHAR(36) PRIMARY KEY,
    provider VARCHAR(40) NOT NULL,
    model VARCHAR(160) NOT NULL,
    base_url VARCHAR(400),
    api_key_ciphertext TEXT,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_by VARCHAR(36) NOT NULL
);

CREATE TABLE usage_counters (
    workspace_id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    usage_day VARCHAR(10) NOT NULL,
    action_count INT NOT NULL DEFAULT 0,
    amount_sum DOUBLE PRECISION NOT NULL DEFAULT 0,
    PRIMARY KEY (workspace_id, agent_id, usage_day)
);

CREATE TABLE playground_sessions (
    id VARCHAR(36) PRIMARY KEY,
    workspace_id VARCHAR(36) NOT NULL,
    user_id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    title VARCHAR(220) NOT NULL,
    transcript TEXT NOT NULL,
    status VARCHAR(30) NOT NULL,
    pending_approval_id VARCHAR(36),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_playground_sessions_workspace ON playground_sessions(workspace_id);
