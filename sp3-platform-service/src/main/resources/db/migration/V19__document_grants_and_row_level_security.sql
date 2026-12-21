-- EPIC-05 / V19: least-privilege grants and row-level security for the document tables.
-- Same tenant-only rule as V16 (no platform-scope clause: platform administrators do not see tenant documents).
-- DELETE is granted on document_chunks only: chunks are derived data and are rebuilt when processing is retried.
-- Documents, versions, links, jobs and attempts are never deleted (decision E-09).
-- The worker leases jobs through knowledge.claim_ingestion_job (V17); no other role may call it.

GRANT SELECT, INSERT, UPDATE ON knowledge.documents TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON knowledge.document_versions TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON knowledge.kb_documents TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON knowledge.ingestion_jobs TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON knowledge.ingestion_attempts TO ${app_role};
GRANT SELECT, INSERT, UPDATE, DELETE ON knowledge.document_chunks TO ${app_role};

ALTER TABLE knowledge.documents ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge.document_versions ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge.kb_documents ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge.ingestion_jobs ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge.ingestion_attempts ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge.document_chunks ENABLE ROW LEVEL SECURITY;

CREATE POLICY documents_select ON knowledge.documents FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY documents_insert ON knowledge.documents FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY documents_update ON knowledge.documents FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY document_versions_select ON knowledge.document_versions FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY document_versions_insert ON knowledge.document_versions FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY document_versions_update ON knowledge.document_versions FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY kb_documents_select ON knowledge.kb_documents FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY kb_documents_insert ON knowledge.kb_documents FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY kb_documents_update ON knowledge.kb_documents FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY ingestion_jobs_select ON knowledge.ingestion_jobs FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY ingestion_jobs_insert ON knowledge.ingestion_jobs FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY ingestion_jobs_update ON knowledge.ingestion_jobs FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY ingestion_attempts_select ON knowledge.ingestion_attempts FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY ingestion_attempts_insert ON knowledge.ingestion_attempts FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY ingestion_attempts_update ON knowledge.ingestion_attempts FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY document_chunks_select ON knowledge.document_chunks FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY document_chunks_insert ON knowledge.document_chunks FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY document_chunks_update ON knowledge.document_chunks FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY document_chunks_delete ON knowledge.document_chunks FOR DELETE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);

REVOKE ALL ON FUNCTION knowledge.claim_ingestion_job(VARCHAR, INTEGER) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION knowledge.claim_ingestion_job(VARCHAR, INTEGER) TO ${app_role};
