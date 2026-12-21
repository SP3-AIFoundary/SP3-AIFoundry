-- EPIC-05 / V17: documents, versions, knowledge-base links, ingestion jobs and attempts, and text chunks.
-- Based on DATABASE.md with these approved decisions (EPIC-05-analysis-and-plan.md section 5):
--   E-02 supported types: PDF, DOCX, plain text, Markdown (the CHECK below; a new type needs a migration, on purpose).
--   E-04 the job table is the queue: workers claim jobs with FOR UPDATE SKIP LOCKED through knowledge.claim_ingestion_job().
--   E-07 a file name is unique within a knowledge base ignoring case (archived documents keep theirs); duplicate content is
--        refused by the application under a lock on the knowledge base.
--   E-09 documents are archived, never deleted: the runtime role gets no DELETE on documents, versions or links.
--   E-11 chunks keep their page number and section; they are derived data and may be rebuilt (delete and insert).
--   E-13 documents belong to a tenant and are linked to knowledge bases through knowledge.kb_documents (one link is created
--        for now). The file name of a document cannot change; a new version records its own original file name.
-- Every table carries tenant_id and references its parents together with the tenant, so a row can never point at another
-- tenant's data. Object keys are tenant-scoped and random; they are never sent to browsers.

-- ---------------------------------------------------------------------------------------------------------------------
-- documents
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE knowledge.documents (
    document_id        UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id          UUID         NOT NULL REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    file_name          VARCHAR(255) NOT NULL,
    status             VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    current_version_id UUID,
    created_by         UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by         UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    archived_by        UUID         REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    archived_at        TIMESTAMPTZ,
    version            BIGINT       NOT NULL DEFAULT 0,

    CONSTRAINT uq_documents_tenant_document UNIQUE (tenant_id, document_id),
    CONSTRAINT ck_documents_file_name CHECK (file_name = btrim(file_name) AND char_length(file_name) BETWEEN 1 AND 255
        AND file_name !~ '[[:cntrl:]]' AND file_name !~ '[/\\]' AND file_name NOT IN ('.', '..')),
    CONSTRAINT ck_documents_status CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    CONSTRAINT ck_documents_archive_columns CHECK (
        (status = 'ARCHIVED' AND archived_at IS NOT NULL AND archived_by IS NOT NULL)
        OR (status = 'ACTIVE' AND archived_at IS NULL AND archived_by IS NULL))
);

CREATE INDEX idx_documents_tenant_status ON knowledge.documents (tenant_id, status);

COMMENT ON TABLE knowledge.documents IS 'Tenant documents (FR-DOC-001). Archived, never deleted. Processing state lives on the version.';

-- ---------------------------------------------------------------------------------------------------------------------
-- document_versions
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE knowledge.document_versions (
    version_id         UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id          UUID         NOT NULL,
    document_id        UUID         NOT NULL,
    version_number     INTEGER      NOT NULL,
    original_file_name VARCHAR(255) NOT NULL,
    mime_type          VARCHAR(100) NOT NULL,
    size_bytes         BIGINT       NOT NULL,
    checksum_sha256    CHAR(64)     NOT NULL,
    object_key         VARCHAR(300) NOT NULL,
    scan_status        VARCHAR(20)  NOT NULL DEFAULT 'NOT_SCANNED',
    processing_status  VARCHAR(20)  NOT NULL DEFAULT 'UPLOADED',
    error_code         VARCHAR(60),
    page_count         INTEGER,
    chunk_count        INTEGER,
    created_by         UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT fk_document_versions_document FOREIGN KEY (tenant_id, document_id)
        REFERENCES knowledge.documents (tenant_id, document_id) ON DELETE RESTRICT,
    CONSTRAINT uq_document_versions_tenant_version UNIQUE (tenant_id, version_id),
    CONSTRAINT uq_document_versions_tenant_document_version UNIQUE (tenant_id, document_id, version_id),
    CONSTRAINT uq_document_versions_number UNIQUE (document_id, version_number),
    CONSTRAINT uq_document_versions_object_key UNIQUE (object_key),
    CONSTRAINT ck_document_versions_number CHECK (version_number >= 1),
    CONSTRAINT ck_document_versions_file_name CHECK (original_file_name = btrim(original_file_name)
        AND char_length(original_file_name) BETWEEN 1 AND 255 AND original_file_name !~ '[[:cntrl:]]'
        AND original_file_name !~ '[/\\]'),
    CONSTRAINT ck_document_versions_mime CHECK (mime_type IN ('application/pdf',
        'application/vnd.openxmlformats-officedocument.wordprocessingml.document', 'text/plain', 'text/markdown')),
    CONSTRAINT ck_document_versions_size CHECK (size_bytes BETWEEN 1 AND 104857600),
    CONSTRAINT ck_document_versions_checksum CHECK (checksum_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_document_versions_object_key CHECK (object_key LIKE 'tenants/' || tenant_id::text || '/%'),
    CONSTRAINT ck_document_versions_scan CHECK (scan_status IN ('NOT_SCANNED', 'CLEAN', 'INFECTED')),
    CONSTRAINT ck_document_versions_processing CHECK (processing_status IN ('UPLOADED', 'QUEUED', 'PROCESSING', 'READY', 'FAILED')),
    CONSTRAINT ck_document_versions_error CHECK ((processing_status = 'FAILED') = (error_code IS NOT NULL)),
    CONSTRAINT ck_document_versions_infected CHECK (scan_status <> 'INFECTED' OR processing_status = 'FAILED'),
    CONSTRAINT ck_document_versions_counts CHECK ((page_count IS NULL OR page_count >= 0) AND (chunk_count IS NULL OR chunk_count >= 0))
);

CREATE INDEX idx_document_versions_tenant_checksum ON knowledge.document_versions (tenant_id, checksum_sha256);

ALTER TABLE knowledge.documents ADD CONSTRAINT fk_documents_current_version FOREIGN KEY (tenant_id, document_id, current_version_id)
    REFERENCES knowledge.document_versions (tenant_id, document_id, version_id) ON DELETE RESTRICT;

COMMENT ON TABLE knowledge.document_versions IS 'One uploaded file per row (FR-DOC-006). Processing status: UPLOADED, QUEUED, PROCESSING, READY (text extracted and chunked), FAILED.';

-- ---------------------------------------------------------------------------------------------------------------------
-- kb_documents: which knowledge bases a document belongs to
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE knowledge.kb_documents (
    kb_id       UUID         NOT NULL,
    document_id UUID         NOT NULL,
    tenant_id   UUID         NOT NULL,
    name_key    VARCHAR(255) NOT NULL,
    added_by    UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    added_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT pk_kb_documents PRIMARY KEY (kb_id, document_id),
    CONSTRAINT fk_kb_documents_kb FOREIGN KEY (tenant_id, kb_id)
        REFERENCES knowledge.knowledge_bases (tenant_id, kb_id) ON DELETE RESTRICT,
    CONSTRAINT fk_kb_documents_document FOREIGN KEY (tenant_id, document_id)
        REFERENCES knowledge.documents (tenant_id, document_id) ON DELETE RESTRICT,
    CONSTRAINT uq_kb_documents_name UNIQUE (kb_id, name_key)
);

CREATE INDEX idx_kb_documents_document ON knowledge.kb_documents (tenant_id, document_id);

COMMENT ON TABLE knowledge.kb_documents IS 'Links documents to knowledge bases. name_key (lower-cased file name, set by trigger) makes file names unique per knowledge base.';

-- ---------------------------------------------------------------------------------------------------------------------
-- ingestion_jobs and ingestion_attempts
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE knowledge.ingestion_jobs (
    job_id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       UUID         NOT NULL,
    document_id     UUID         NOT NULL,
    version_id      UUID         NOT NULL,
    status          VARCHAR(20)  NOT NULL DEFAULT 'QUEUED',
    attempt_count   INTEGER      NOT NULL DEFAULT 0,
    max_attempts    INTEGER      NOT NULL DEFAULT 3,
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    locked_by       VARCHAR(100),
    lease_until     TIMESTAMPTZ,
    error_code      VARCHAR(60),
    requested_by    UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    finished_at     TIMESTAMPTZ,

    CONSTRAINT fk_ingestion_jobs_version FOREIGN KEY (tenant_id, document_id, version_id)
        REFERENCES knowledge.document_versions (tenant_id, document_id, version_id) ON DELETE RESTRICT,
    CONSTRAINT uq_ingestion_jobs_tenant_job UNIQUE (tenant_id, job_id),
    CONSTRAINT ck_ingestion_jobs_status CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_ingestion_jobs_attempts CHECK (max_attempts BETWEEN 1 AND 10 AND attempt_count BETWEEN 0 AND max_attempts),
    CONSTRAINT ck_ingestion_jobs_lease CHECK (
        (status = 'RUNNING' AND locked_by IS NOT NULL AND lease_until IS NOT NULL)
        OR (status <> 'RUNNING' AND locked_by IS NULL AND lease_until IS NULL)),
    CONSTRAINT ck_ingestion_jobs_finished CHECK ((status IN ('SUCCEEDED', 'FAILED', 'CANCELLED')) = (finished_at IS NOT NULL)),
    CONSTRAINT ck_ingestion_jobs_error CHECK (error_code IS NULL OR status = 'FAILED')
);

-- at most one open job per version, so a double click or a double retry cannot queue the same work twice
CREATE UNIQUE INDEX uq_ingestion_jobs_open_per_version ON knowledge.ingestion_jobs (version_id) WHERE status IN ('QUEUED', 'RUNNING');
CREATE INDEX idx_ingestion_jobs_queue ON knowledge.ingestion_jobs (next_attempt_at) WHERE status = 'QUEUED';
CREATE INDEX idx_ingestion_jobs_lease ON knowledge.ingestion_jobs (lease_until) WHERE status = 'RUNNING';
CREATE INDEX idx_ingestion_jobs_document ON knowledge.ingestion_jobs (tenant_id, document_id, created_at DESC);

CREATE TABLE knowledge.ingestion_attempts (
    attempt_id     UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id      UUID        NOT NULL,
    job_id         UUID        NOT NULL,
    attempt_number INTEGER     NOT NULL,
    worker_id      VARCHAR(100) NOT NULL,
    outcome        VARCHAR(20) NOT NULL DEFAULT 'RUNNING',
    error_code     VARCHAR(60),
    started_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at    TIMESTAMPTZ,

    CONSTRAINT fk_ingestion_attempts_job FOREIGN KEY (tenant_id, job_id)
        REFERENCES knowledge.ingestion_jobs (tenant_id, job_id) ON DELETE RESTRICT,
    CONSTRAINT uq_ingestion_attempts_number UNIQUE (job_id, attempt_number),
    CONSTRAINT ck_ingestion_attempts_number CHECK (attempt_number >= 1),
    CONSTRAINT ck_ingestion_attempts_outcome CHECK (outcome IN ('RUNNING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT ck_ingestion_attempts_finished CHECK ((outcome = 'RUNNING') = (finished_at IS NULL)),
    CONSTRAINT ck_ingestion_attempts_error CHECK (error_code IS NULL OR outcome = 'FAILED')
);

CREATE UNIQUE INDEX uq_ingestion_attempts_running ON knowledge.ingestion_attempts (job_id) WHERE outcome = 'RUNNING';

COMMENT ON TABLE knowledge.ingestion_jobs IS 'Work queue and processing history (FR-DOC-004, FR-DOC-006, FR-DOC-007). A retry is a new job for the same version.';
COMMENT ON TABLE knowledge.ingestion_attempts IS 'Every try of a job, with its outcome and a safe error code. Never contains file content.';

-- ---------------------------------------------------------------------------------------------------------------------
-- document_chunks: extracted text, split for retrieval (EPIC-06 adds embeddings)
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE knowledge.document_chunks (
    chunk_id     UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id    UUID        NOT NULL,
    document_id  UUID        NOT NULL,
    version_id   UUID        NOT NULL,
    chunk_number INTEGER     NOT NULL,
    content      TEXT        NOT NULL,
    page_number  INTEGER,
    section_path TEXT,
    metadata_json JSONB      NOT NULL DEFAULT '{}'::jsonb,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT fk_document_chunks_version FOREIGN KEY (tenant_id, document_id, version_id)
        REFERENCES knowledge.document_versions (tenant_id, document_id, version_id) ON DELETE RESTRICT,
    CONSTRAINT uq_document_chunks_number UNIQUE (version_id, chunk_number),
    CONSTRAINT ck_document_chunks_number CHECK (chunk_number >= 0),
    CONSTRAINT ck_document_chunks_content CHECK (char_length(content) BETWEEN 1 AND 20000),
    CONSTRAINT ck_document_chunks_page CHECK (page_number IS NULL OR page_number >= 1),
    CONSTRAINT ck_document_chunks_metadata CHECK (jsonb_typeof(metadata_json) = 'object')
);

CREATE INDEX idx_document_chunks_document ON knowledge.document_chunks (tenant_id, document_id, version_id);

COMMENT ON TABLE knowledge.document_chunks IS 'Extracted text of a version, split into chunks with page numbers (FR-RAG-001). Derived data: rebuilt on retry.';

-- ---------------------------------------------------------------------------------------------------------------------
-- triggers
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TRIGGER trg_documents_set_updated_at BEFORE UPDATE ON knowledge.documents
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();
CREATE TRIGGER trg_document_versions_set_updated_at BEFORE UPDATE ON knowledge.document_versions
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();
CREATE TRIGGER trg_ingestion_jobs_set_updated_at BEFORE UPDATE ON knowledge.ingestion_jobs
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

-- documents and new versions and links are accepted only while the tenant is ACTIVE (same rule as knowledge bases, C-07).
-- Processing results (version status, jobs, attempts, chunks) are not covered: a worker may finish work for a suspended tenant.
CREATE FUNCTION knowledge.require_active_tenant_for_documents() RETURNS trigger
    LANGUAGE plpgsql AS $$
DECLARE
    tenant_status VARCHAR(30);
BEGIN
    SELECT status INTO tenant_status FROM platform.tenants WHERE tenant_id = NEW.tenant_id;
    IF tenant_status IS DISTINCT FROM 'ACTIVE' THEN
        RAISE EXCEPTION 'Documents can only be changed while the tenant is ACTIVE' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_documents_active_tenant BEFORE INSERT OR UPDATE ON knowledge.documents
    FOR EACH ROW EXECUTE FUNCTION knowledge.require_active_tenant_for_documents();
CREATE TRIGGER trg_document_versions_active_tenant BEFORE INSERT ON knowledge.document_versions
    FOR EACH ROW EXECUTE FUNCTION knowledge.require_active_tenant_for_documents();
CREATE TRIGGER trg_kb_documents_active_tenant BEFORE INSERT ON knowledge.kb_documents
    FOR EACH ROW EXECUTE FUNCTION knowledge.require_active_tenant_for_documents();

-- identity of a document: tenant, id, file name and creation details never change
CREATE FUNCTION knowledge.reject_document_identity_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.document_id IS DISTINCT FROM OLD.document_id
       OR NEW.tenant_id IS DISTINCT FROM OLD.tenant_id
       OR NEW.file_name IS DISTINCT FROM OLD.file_name
       OR NEW.created_by IS DISTINCT FROM OLD.created_by
       OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'The identity, tenant, file name and creation details of a document are immutable (%)', OLD.document_id
            USING ERRCODE = 'check_violation';
    END IF;
    -- an archived document keeps its current version until it is restored
    IF OLD.status = 'ARCHIVED' AND NEW.status = 'ARCHIVED' AND NEW.current_version_id IS DISTINCT FROM OLD.current_version_id THEN
        RAISE EXCEPTION 'An archived document cannot get a new version (%)', OLD.document_id USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_documents_identity_immutable BEFORE UPDATE ON knowledge.documents
    FOR EACH ROW EXECUTE FUNCTION knowledge.reject_document_identity_change();

-- a version describes one stored file: everything except its processing outcome is fixed once written
CREATE FUNCTION knowledge.reject_version_content_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.version_id IS DISTINCT FROM OLD.version_id
       OR NEW.tenant_id IS DISTINCT FROM OLD.tenant_id
       OR NEW.document_id IS DISTINCT FROM OLD.document_id
       OR NEW.version_number IS DISTINCT FROM OLD.version_number
       OR NEW.original_file_name IS DISTINCT FROM OLD.original_file_name
       OR NEW.mime_type IS DISTINCT FROM OLD.mime_type
       OR NEW.size_bytes IS DISTINCT FROM OLD.size_bytes
       OR NEW.checksum_sha256 IS DISTINCT FROM OLD.checksum_sha256
       OR NEW.object_key IS DISTINCT FROM OLD.object_key
       OR NEW.created_by IS DISTINCT FROM OLD.created_by
       OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'The stored file details of a document version are immutable (%)', OLD.version_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_document_versions_content_immutable BEFORE UPDATE ON knowledge.document_versions
    FOR EACH ROW EXECUTE FUNCTION knowledge.reject_version_content_change();

-- a new version needs an ACTIVE document
CREATE FUNCTION knowledge.require_active_document() RETURNS trigger
    LANGUAGE plpgsql AS $$
DECLARE
    doc_status VARCHAR(20);
BEGIN
    SELECT status INTO doc_status FROM knowledge.documents WHERE tenant_id = NEW.tenant_id AND document_id = NEW.document_id;
    IF doc_status IS DISTINCT FROM 'ACTIVE' THEN
        RAISE EXCEPTION 'Versions can only be added to an ACTIVE document' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_document_versions_active_document BEFORE INSERT ON knowledge.document_versions
    FOR EACH ROW EXECUTE FUNCTION knowledge.require_active_document();

-- links: the knowledge base must be ACTIVE, and the name key always comes from the document itself
CREATE FUNCTION knowledge.prepare_kb_document() RETURNS trigger
    LANGUAGE plpgsql AS $$
DECLARE
    kb_status VARCHAR(20);
    doc_name  VARCHAR(255);
BEGIN
    SELECT status INTO kb_status FROM knowledge.knowledge_bases WHERE tenant_id = NEW.tenant_id AND kb_id = NEW.kb_id;
    IF kb_status IS DISTINCT FROM 'ACTIVE' THEN
        RAISE EXCEPTION 'Documents can only be added to an ACTIVE knowledge base' USING ERRCODE = 'check_violation';
    END IF;
    SELECT file_name INTO doc_name FROM knowledge.documents WHERE tenant_id = NEW.tenant_id AND document_id = NEW.document_id;
    NEW.name_key := lower(doc_name);
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_kb_documents_prepare BEFORE INSERT ON knowledge.kb_documents
    FOR EACH ROW EXECUTE FUNCTION knowledge.prepare_kb_document();

-- ---------------------------------------------------------------------------------------------------------------------
-- claim_ingestion_job: the only way a worker sees jobs of all tenants
-- ---------------------------------------------------------------------------------------------------------------------
-- Row-level security hides every job from a session that has no tenant context, which is right for the API. A worker must
-- find the next job whatever its tenant, so it calls this function. It runs with the rights of the table owner but can do
-- exactly one thing: lease the oldest due job (or one whose lease expired) and return its identifiers. After that the worker
-- sets the job's tenant context and works under the normal row-level security. A job that ran out of attempts after a crash
-- is closed as FAILED here instead of being handed out again.
CREATE FUNCTION knowledge.claim_ingestion_job(p_worker VARCHAR, p_lease_seconds INTEGER)
RETURNS TABLE (out_job_id UUID, out_tenant_id UUID, out_document_id UUID, out_version_id UUID, out_attempt_number INTEGER)
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    j knowledge.ingestion_jobs%ROWTYPE;
BEGIN
    IF p_worker IS NULL OR btrim(p_worker) = '' OR char_length(p_worker) > 100 THEN
        RAISE EXCEPTION 'A worker name of 1 to 100 characters is required' USING ERRCODE = 'invalid_parameter_value';
    END IF;
    IF p_lease_seconds IS NULL OR p_lease_seconds < 10 OR p_lease_seconds > 3600 THEN
        RAISE EXCEPTION 'The lease must be between 10 and 3600 seconds' USING ERRCODE = 'invalid_parameter_value';
    END IF;

    SELECT * INTO j FROM knowledge.ingestion_jobs q
     WHERE (q.status = 'QUEUED' AND q.next_attempt_at <= now()) OR (q.status = 'RUNNING' AND q.lease_until < now())
     ORDER BY q.next_attempt_at, q.created_at
     FOR UPDATE SKIP LOCKED LIMIT 1;
    IF NOT FOUND THEN
        RETURN;
    END IF;

    -- an earlier attempt that never reported back (worker crashed or timed out)
    UPDATE knowledge.ingestion_attempts a SET outcome = 'FAILED', error_code = 'LEASE_EXPIRED', finished_at = now()
     WHERE a.job_id = j.job_id AND a.outcome = 'RUNNING';

    IF j.attempt_count >= j.max_attempts THEN
        UPDATE knowledge.ingestion_jobs q SET status = 'FAILED', error_code = 'MAX_ATTEMPTS_EXCEEDED', finished_at = now(),
               locked_by = NULL, lease_until = NULL WHERE q.job_id = j.job_id;
        UPDATE knowledge.document_versions v SET processing_status = 'FAILED', error_code = 'MAX_ATTEMPTS_EXCEEDED'
         WHERE v.version_id = j.version_id AND v.processing_status IN ('QUEUED', 'PROCESSING');
        RETURN;
    END IF;

    UPDATE knowledge.ingestion_jobs q SET status = 'RUNNING', attempt_count = q.attempt_count + 1, locked_by = p_worker,
           lease_until = now() + make_interval(secs => p_lease_seconds)
     WHERE q.job_id = j.job_id RETURNING * INTO j;
    INSERT INTO knowledge.ingestion_attempts (tenant_id, job_id, attempt_number, worker_id)
    VALUES (j.tenant_id, j.job_id, j.attempt_count, p_worker);
    UPDATE knowledge.document_versions v SET processing_status = 'PROCESSING', error_code = NULL
     WHERE v.version_id = j.version_id AND v.processing_status IN ('QUEUED', 'PROCESSING');

    RETURN QUERY SELECT j.job_id, j.tenant_id, j.document_id, j.version_id, j.attempt_count;
END;
$$;

COMMENT ON FUNCTION knowledge.claim_ingestion_job(VARCHAR, INTEGER) IS 'Leases the next due ingestion job for a worker (SECURITY DEFINER, returns identifiers only).';
