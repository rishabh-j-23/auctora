-- Postgres-only hardening. Row level security is enabled in a later migration once
-- the application consistently sets app.tenant_id on every transaction.
-- This file exists so the postgres-specific Flyway location resolves.
SELECT 1;
