-- EPIC-07 / V23: least-privilege grants and row-level security for departments and document access.
-- Tenant-only rule as in V19 (platform administrators do not see tenant departments or document access lists).
-- document_acl has no UPDATE right: the application replaces the list (delete, then insert). user_departments likewise.

GRANT SELECT, INSERT, UPDATE, DELETE ON identity.departments TO ${app_role};
GRANT SELECT, INSERT, DELETE ON identity.user_departments TO ${app_role};
GRANT SELECT, INSERT, DELETE ON knowledge.document_acl TO ${app_role};

ALTER TABLE identity.departments ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.user_departments ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge.document_acl ENABLE ROW LEVEL SECURITY;

CREATE POLICY departments_select ON identity.departments FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY departments_insert ON identity.departments FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY departments_update ON identity.departments FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY departments_delete ON identity.departments FOR DELETE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);

CREATE POLICY user_departments_select ON identity.user_departments FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY user_departments_insert ON identity.user_departments FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY user_departments_delete ON identity.user_departments FOR DELETE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);

CREATE POLICY document_acl_select ON knowledge.document_acl FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY document_acl_insert ON knowledge.document_acl FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY document_acl_delete ON knowledge.document_acl FOR DELETE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);

REVOKE ALL ON FUNCTION knowledge.readable_documents(UUID, UUID) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION knowledge.readable_documents(UUID, UUID) TO ${app_role};
REVOKE ALL ON FUNCTION knowledge.can_read_document(UUID, UUID, UUID) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION knowledge.can_read_document(UUID, UUID, UUID) TO ${app_role};
REVOKE ALL ON FUNCTION knowledge.require_restricted_document() FROM PUBLIC;
