CREATE TABLE policy_shadow (
    workspace_id VARCHAR(36) PRIMARY KEY,
    name VARCHAR(160) NOT NULL,
    require_intent_check BOOLEAN NOT NULL DEFAULT FALSE,
    max_actions_per_day INT NOT NULL DEFAULT 500,
    max_daily_amount DOUBLE PRECISION NOT NULL DEFAULT 1000,
    rules TEXT NOT NULL,
    created_by VARCHAR(36) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
