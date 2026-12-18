-- EPIC-04 / V16: least-privilege grants for the runtime role and row-level security on the knowledge schema.
-- Same transaction-local settings as V10 and V13. A knowledge base is visible and writable only inside a transaction whose
-- sp3.tenant_id is the knowledge base's tenant. There is deliberately no platform-scope clause (decision C-03: platform
-- administrators do not see tenant knowledge bases), and nothing is ever deleted, so DELETE is not granted.

GRANT USAGE ON SCHEMA knowledge TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON knowledge.knowledge_bases TO ${app_role};

ALTER TABLE knowledge.knowledge_bases ENABLE ROW LEVEL SECURITY;

CREATE POLICY knowledge_bases_select ON knowledge.knowledge_bases FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY knowledge_bases_insert ON knowledge.knowledge_bases FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY knowledge_bases_update ON knowledge.knowledge_bases FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
