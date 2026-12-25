-- Tenant RLS for the M3.8 shared-state tables.
ALTER TABLE workspace_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE workspace_events FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON workspace_events
    USING (workspace_id = nullif(current_setting('app.tenant_id', true), ''))
    WITH CHECK (workspace_id = nullif(current_setting('app.tenant_id', true), ''));

ALTER TABLE mock_saas_state ENABLE ROW LEVEL SECURITY;
ALTER TABLE mock_saas_state FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON mock_saas_state
    USING (workspace_id = nullif(current_setting('app.tenant_id', true), ''))
    WITH CHECK (workspace_id = nullif(current_setting('app.tenant_id', true), ''));
