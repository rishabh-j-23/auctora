-- Tenant RLS for the M4.1 teams table.
ALTER TABLE teams ENABLE ROW LEVEL SECURITY;
ALTER TABLE teams FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON teams
    USING (workspace_id = nullif(current_setting('app.tenant_id', true), ''))
    WITH CHECK (workspace_id = nullif(current_setting('app.tenant_id', true), ''));
