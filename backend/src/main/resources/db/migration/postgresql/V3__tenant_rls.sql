-- PostgreSQL row-level security for multi-tenant isolation (M2.2).
-- Runtime connections drop to the NOLOGIN, NOBYPASSRLS `auctora_app` role and set
-- `app.tenant_id` per connection. Every workspace-scoped table is FORCE-protected so even
-- table owners are subject to the policy; Flyway and explicit bootstrap paths run as the
-- configured superuser and bypass RLS.
DO $$
DECLARE
    tbl text;
    tenant_expr text := 'nullif(current_setting(''app.tenant_id'', true), '''')';
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'auctora_app') THEN
        CREATE ROLE auctora_app NOLOGIN NOBYPASSRLS;
    END IF;

    GRANT auctora_app TO CURRENT_USER;
    GRANT USAGE ON SCHEMA public TO auctora_app;
    GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO auctora_app;
    ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO auctora_app;

    FOR tbl IN
        SELECT table_name FROM information_schema.columns
        WHERE table_schema = 'public' AND column_name = 'workspace_id'
          AND data_type = 'character varying'
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', tbl);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', tbl);
        EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON %I', tbl);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (workspace_id = %s) WITH CHECK (workspace_id = %s)',
            tbl, tenant_expr, tenant_expr);
    END LOOP;

    -- workspaces is keyed by its own id instead of a workspace_id column.
    ALTER TABLE workspaces ENABLE ROW LEVEL SECURITY;
    ALTER TABLE workspaces FORCE ROW LEVEL SECURITY;
    DROP POLICY IF EXISTS tenant_isolation ON workspaces;
    EXECUTE format(
        'CREATE POLICY tenant_isolation ON workspaces USING (id = %s) WITH CHECK (id = %s)',
        tenant_expr, tenant_expr);

    -- Only members of the active workspace are visible; bootstrap (login/signup) uses the
    -- superuser datasource and is therefore unaffected.
    ALTER TABLE users ENABLE ROW LEVEL SECURITY;
    ALTER TABLE users FORCE ROW LEVEL SECURITY;
    DROP POLICY IF EXISTS tenant_member_visible ON users;
    EXECUTE format(
        'CREATE POLICY tenant_member_visible ON users USING (EXISTS (SELECT 1 FROM memberships m WHERE m.user_id = users.id AND m.workspace_id = %s))',
        tenant_expr);
END $$;
