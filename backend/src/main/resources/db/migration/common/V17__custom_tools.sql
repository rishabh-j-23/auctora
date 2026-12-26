-- User-defined tools execute against an admin-configured HTTP endpoint.
-- Built-in demo tools keep target_url = NULL and use the in-process mock SaaS executor.
ALTER TABLE tools ADD COLUMN target_url VARCHAR(1000);
ALTER TABLE tools ADD COLUMN http_method VARCHAR(10) NOT NULL DEFAULT 'POST';
