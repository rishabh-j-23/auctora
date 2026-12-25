-- Tenant RLS for the M3.5 oauth_pending_connections table.
ALTER TABLE oauth_pending_connections ENABLE ROW LEVEL SECURITY;
ALTER TABLE oauth_pending_connections FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON oauth_pending_connections
    USING (workspace_id = nullif(current_setting('app.tenant_id', true), ''))
    WITH CHECK (workspace_id = nullif(current_setting('app.tenant_id', true), ''));
