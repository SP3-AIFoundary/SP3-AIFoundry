-- EPIC-06 / V21: least-privilege grants and row-level security for chunk_embeddings.
-- Same tenant-only rule as V19. Vectors are written once and deleted (re-index, or with their chunk); there is no UPDATE right.
-- The indexing worker leases versions through knowledge.claim_indexing_version (V20); no other role may call it.

GRANT SELECT, INSERT, DELETE ON knowledge.chunk_embeddings TO ${app_role};

ALTER TABLE knowledge.chunk_embeddings ENABLE ROW LEVEL SECURITY;

CREATE POLICY chunk_embeddings_select ON knowledge.chunk_embeddings FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY chunk_embeddings_insert ON knowledge.chunk_embeddings FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY chunk_embeddings_delete ON knowledge.chunk_embeddings FOR DELETE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);

REVOKE ALL ON FUNCTION knowledge.claim_indexing_version(VARCHAR, INTEGER, INTEGER) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION knowledge.claim_indexing_version(VARCHAR, INTEGER, INTEGER) TO ${app_role};

-- the check function reads other tenants' tables as owner on purpose; nobody calls it directly
REVOKE ALL ON FUNCTION knowledge.check_kb_embedding_config() FROM PUBLIC;
