-- EPIC-06 / V20: embeddings and vector indexing (FR-RAG-002, decisions F-01..F-12).
-- Needs the pgvector extension. If the migrator role may not create extensions, a superuser runs once, in this database:
--     CREATE EXTENSION IF NOT EXISTS vector;
-- (this statement then does nothing). The vector size is fixed at 1024 (F-02); another size needs its own migration and a re-index.

CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;

-- ---------------------------------------------------------------------------------------------------------------------
-- document_versions: INDEXED status and the state of the indexing work
-- ---------------------------------------------------------------------------------------------------------------------
ALTER TABLE knowledge.document_versions DROP CONSTRAINT ck_document_versions_processing;
ALTER TABLE knowledge.document_versions ADD CONSTRAINT ck_document_versions_processing
    CHECK (processing_status IN ('UPLOADED', 'QUEUED', 'PROCESSING', 'READY', 'INDEXED', 'FAILED'));

ALTER TABLE knowledge.document_versions
    ADD COLUMN index_attempts      INTEGER      NOT NULL DEFAULT 0,
    ADD COLUMN index_next_attempt_at TIMESTAMPTZ,
    ADD COLUMN index_locked_by     VARCHAR(100),
    ADD COLUMN index_lease_until   TIMESTAMPTZ,
    ADD COLUMN indexed_at          TIMESTAMPTZ,
    ADD CONSTRAINT ck_document_versions_index_attempts CHECK (index_attempts >= 0),
    ADD CONSTRAINT ck_document_versions_index_lease CHECK ((index_locked_by IS NULL) = (index_lease_until IS NULL)),
    ADD CONSTRAINT ck_document_versions_indexed_at CHECK ((processing_status = 'INDEXED') = (indexed_at IS NOT NULL));

COMMENT ON TABLE knowledge.document_versions IS 'One uploaded file per row (FR-DOC-006). Processing status: UPLOADED, QUEUED, PROCESSING, READY (text extracted and chunked), INDEXED (embeddings stored), FAILED.';

-- ---------------------------------------------------------------------------------------------------------------------
-- knowledge_bases: which embedding model the base uses (F-05)
-- ---------------------------------------------------------------------------------------------------------------------
ALTER TABLE knowledge.knowledge_bases
    ADD COLUMN embedding_config_id UUID REFERENCES ai_model.tenant_model_configs (config_id) ON DELETE RESTRICT;

COMMENT ON COLUMN knowledge.knowledge_bases.embedding_config_id IS 'The tenant''s enabled EMBEDDING model used to index this base. Fixed while vectors exist; change it by re-indexing (F-05, F-09).';

-- ---------------------------------------------------------------------------------------------------------------------
-- chunk_embeddings
-- ---------------------------------------------------------------------------------------------------------------------
-- Unique keys so that an embedding row can only point at a chunk of the same tenant, document and version.
ALTER TABLE knowledge.document_chunks
    ADD CONSTRAINT uq_document_chunks_tenant_doc_version_chunk UNIQUE (tenant_id, document_id, version_id, chunk_id);

CREATE TABLE knowledge.chunk_embeddings (
    chunk_id             UUID         PRIMARY KEY,
    tenant_id            UUID         NOT NULL,
    document_id          UUID         NOT NULL,
    version_id           UUID         NOT NULL,
    embedding_model_code VARCHAR(200) NOT NULL,
    embedding_version    VARCHAR(30)  NOT NULL DEFAULT 'v1',
    embedding            public.vector(1024) NOT NULL,
    token_count          INTEGER,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT fk_chunk_embeddings_chunk FOREIGN KEY (tenant_id, document_id, version_id, chunk_id)
        REFERENCES knowledge.document_chunks (tenant_id, document_id, version_id, chunk_id) ON DELETE CASCADE,
    CONSTRAINT ck_chunk_embeddings_model CHECK (embedding_model_code = btrim(embedding_model_code) AND embedding_model_code <> ''),
    CONSTRAINT ck_chunk_embeddings_tokens CHECK (token_count IS NULL OR token_count >= 0)
);

-- Exact search first (F-06): no vector index. The tenant and version columns serve the filter. Add HNSW only after measuring.
CREATE INDEX idx_chunk_embeddings_version ON knowledge.chunk_embeddings (tenant_id, version_id);

COMMENT ON TABLE knowledge.chunk_embeddings IS 'One vector per chunk (FR-RAG-002) with the model code and embedding version. Derived data: deleted with its chunk and rebuilt by re-indexing.';

-- ---------------------------------------------------------------------------------------------------------------------
-- the model of a knowledge base: right tenant, right purpose, right size, not changed while vectors exist
-- ---------------------------------------------------------------------------------------------------------------------
CREATE FUNCTION knowledge.check_kb_embedding_config() RETURNS trigger
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    cfg_tenant  UUID;
    cfg_purpose VARCHAR(20);
    dims        INTEGER;
BEGIN
    IF NEW.embedding_config_id IS NULL OR (TG_OP = 'UPDATE' AND NEW.embedding_config_id IS NOT DISTINCT FROM OLD.embedding_config_id) THEN
        IF TG_OP = 'UPDATE' AND NEW.embedding_config_id IS NULL AND OLD.embedding_config_id IS NOT NULL
           AND EXISTS (SELECT 1 FROM knowledge.chunk_embeddings ce JOIN knowledge.kb_documents kd
                        ON kd.tenant_id = ce.tenant_id AND kd.document_id = ce.document_id WHERE kd.kb_id = OLD.kb_id) THEN
            RAISE EXCEPTION 'The embedding model cannot be removed while vectors exist; re-index first (%)', OLD.kb_id
                USING ERRCODE = 'check_violation';
        END IF;
        RETURN NEW;
    END IF;

    SELECT c.tenant_id, c.purpose, m.embedding_dimensions INTO cfg_tenant, cfg_purpose, dims
      FROM ai_model.tenant_model_configs c JOIN ai_model.model_catalog m ON m.model_id = c.model_id
     WHERE c.config_id = NEW.embedding_config_id;
    IF cfg_tenant IS DISTINCT FROM NEW.tenant_id THEN
        RAISE EXCEPTION 'The embedding model must be one of this tenant''s models' USING ERRCODE = 'check_violation';
    END IF;
    IF cfg_purpose IS DISTINCT FROM 'EMBEDDING' THEN
        RAISE EXCEPTION 'The model is not enabled for embeddings' USING ERRCODE = 'check_violation';
    END IF;
    IF dims IS DISTINCT FROM 1024 THEN
        RAISE EXCEPTION 'Only embedding models with 1024 dimensions are supported (this one has %)', dims USING ERRCODE = 'check_violation';
    END IF;

    IF TG_OP = 'UPDATE' AND OLD.embedding_config_id IS NOT NULL
       AND EXISTS (SELECT 1 FROM knowledge.chunk_embeddings ce JOIN knowledge.kb_documents kd
                    ON kd.tenant_id = ce.tenant_id AND kd.document_id = ce.document_id WHERE kd.kb_id = OLD.kb_id) THEN
        RAISE EXCEPTION 'The embedding model cannot change while vectors exist; re-index first (%)', OLD.kb_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_knowledge_bases_embedding_config
    BEFORE INSERT OR UPDATE OF embedding_config_id ON knowledge.knowledge_bases
    FOR EACH ROW EXECUTE FUNCTION knowledge.check_kb_embedding_config();

-- ---------------------------------------------------------------------------------------------------------------------
-- claim_indexing_version: the only way the indexing worker sees versions of all tenants
-- ---------------------------------------------------------------------------------------------------------------------
-- Same idea as claim_ingestion_job (V17): row-level security hides everything from a session without tenant context, so the
-- worker leases the next READY version through this function and then works under the normal rules for that tenant.
-- A version is due when it is the current version of an ACTIVE document in an ACTIVE knowledge base that has an enabled
-- embedding model, in an ACTIVE tenant, and it is READY and not waiting for a retry. A version that has used all its attempts
-- is closed as FAILED here instead of being handed out again.
CREATE FUNCTION knowledge.claim_indexing_version(p_worker VARCHAR, p_lease_seconds INTEGER, p_max_attempts INTEGER)
RETURNS TABLE (out_tenant_id UUID, out_document_id UUID, out_version_id UUID, out_kb_id UUID, out_config_id UUID, out_attempt_number INTEGER)
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    v knowledge.document_versions%ROWTYPE;
    kb UUID;
    cfg UUID;
BEGIN
    IF p_worker IS NULL OR btrim(p_worker) = '' OR char_length(p_worker) > 100 THEN
        RAISE EXCEPTION 'A worker name of 1 to 100 characters is required' USING ERRCODE = 'invalid_parameter_value';
    END IF;
    IF p_lease_seconds IS NULL OR p_lease_seconds < 10 OR p_lease_seconds > 3600 THEN
        RAISE EXCEPTION 'The lease must be between 10 and 3600 seconds' USING ERRCODE = 'invalid_parameter_value';
    END IF;
    IF p_max_attempts IS NULL OR p_max_attempts < 1 OR p_max_attempts > 20 THEN
        RAISE EXCEPTION 'The attempt limit must be between 1 and 20' USING ERRCODE = 'invalid_parameter_value';
    END IF;

    SELECT x.* INTO v FROM knowledge.document_versions x
      JOIN knowledge.documents d ON d.tenant_id = x.tenant_id AND d.document_id = x.document_id
                                AND d.current_version_id = x.version_id AND d.status = 'ACTIVE'
      JOIN platform.tenants t ON t.tenant_id = x.tenant_id AND t.status = 'ACTIVE'
     WHERE x.processing_status = 'READY'
       AND (x.index_next_attempt_at IS NULL OR x.index_next_attempt_at <= now())
       AND (x.index_lease_until IS NULL OR x.index_lease_until < now())
       AND EXISTS (SELECT 1 FROM knowledge.kb_documents kd
                     JOIN knowledge.knowledge_bases b ON b.tenant_id = kd.tenant_id AND b.kb_id = kd.kb_id AND b.status = 'ACTIVE'
                     JOIN ai_model.tenant_model_configs c ON c.config_id = b.embedding_config_id AND c.enabled
                    WHERE kd.tenant_id = x.tenant_id AND kd.document_id = x.document_id)
     ORDER BY coalesce(x.index_next_attempt_at, x.created_at), x.created_at
     FOR UPDATE OF x SKIP LOCKED LIMIT 1;
    IF NOT FOUND THEN
        RETURN;
    END IF;

    IF v.index_attempts >= p_max_attempts THEN
        UPDATE knowledge.document_versions q SET processing_status = 'FAILED', error_code = 'MAX_ATTEMPTS_EXCEEDED',
               index_locked_by = NULL, index_lease_until = NULL, index_next_attempt_at = NULL
         WHERE q.version_id = v.version_id;
        RETURN;
    END IF;

    SELECT b.kb_id, b.embedding_config_id INTO kb, cfg
      FROM knowledge.kb_documents kd
      JOIN knowledge.knowledge_bases b ON b.tenant_id = kd.tenant_id AND b.kb_id = kd.kb_id AND b.status = 'ACTIVE'
      JOIN ai_model.tenant_model_configs c ON c.config_id = b.embedding_config_id AND c.enabled
     WHERE kd.tenant_id = v.tenant_id AND kd.document_id = v.document_id
     ORDER BY kd.added_at LIMIT 1;

    UPDATE knowledge.document_versions q SET index_attempts = q.index_attempts + 1, index_locked_by = p_worker,
           index_lease_until = now() + make_interval(secs => p_lease_seconds), index_next_attempt_at = NULL
     WHERE q.version_id = v.version_id RETURNING q.index_attempts INTO v.index_attempts;

    RETURN QUERY SELECT v.tenant_id, v.document_id, v.version_id, kb, cfg, v.index_attempts;
END;
$$;

COMMENT ON FUNCTION knowledge.claim_indexing_version(VARCHAR, INTEGER, INTEGER) IS 'Leases the next READY version that needs embeddings (SECURITY DEFINER, returns identifiers only).';
