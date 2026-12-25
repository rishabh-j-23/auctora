-- Tenant RLS for the M3.3 policy_shadow table (V3 created policies for pre-existing tables).
ALTER TABLE policy_shadow ENABLE ROW LEVEL SECURITY;
ALTER TABLE policy_shadow FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON policy_shadow
    USING (workspace_id = nullif(current_setting('app.tenant_id', true), ''))
    WITH CHECK (workspace_id = nullif(current_setting('app.tenant_id', true), ''));
