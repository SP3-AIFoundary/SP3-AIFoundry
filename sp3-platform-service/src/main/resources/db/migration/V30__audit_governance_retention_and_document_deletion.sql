-- EPIC-11 / V30: audit indexes, retention policies, legal hold and the tombstone for permanently deleted documents.
-- Decisions E-01 to E-14 as approved ("approve defaults"). Nothing here chooses a retention period: every period starts empty,
-- which means "keep". The rules of who may delete what live in the database as well as in the application, so one forgotten
-- check cannot delete evidence:
--   * a legal hold blocks every purge and every permanent deletion (documents, conversations, usage records);
--   * a purge can only remove rows that are older than a period the tenant has explicitly set;
--   * only an ARCHIVED document can be deleted for good, and a deleted document can never come back.

-- ---------------------------------------------------------------------------------------------------------------------
-- audit viewer: indexes for the filters (the log itself stays append-only, V4)
-- ---------------------------------------------------------------------------------------------------------------------
CREATE INDEX idx_audit_logs_tenant_action ON governance.audit_logs (tenant_id, action, created_at DESC);
CREATE INDEX idx_audit_logs_tenant_actor ON governance.audit_logs (tenant_id, actor_user_id, created_at DESC) WHERE actor_user_id IS NOT NULL;
CREATE INDEX idx_audit_logs_created ON governance.audit_logs (created_at DESC, audit_id DESC);
CREATE INDEX idx_audit_logs_action ON governance.audit_logs (action, created_at DESC);

-- ---------------------------------------------------------------------------------------------------------------------
-- retention: platform bounds and the tenant's own periods (E-09)
-- ---------------------------------------------------------------------------------------------------------------------
-- The platform can set a minimum and a maximum number of days a tenant may choose; empty means no bound. Seeded empty.
CREATE TABLE governance.retention_bounds (
    kind       VARCHAR(30)  PRIMARY KEY,
    min_days   INTEGER,
    max_days   INTEGER,
    version    BIGINT       NOT NULL DEFAULT 0,
    updated_by UUID         REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT ck_retention_bounds_kind CHECK (kind IN ('CONVERSATION', 'USAGE_RECORD')),
    CONSTRAINT ck_retention_bounds_min CHECK (min_days IS NULL OR min_days BETWEEN 1 AND 36500),
    CONSTRAINT ck_retention_bounds_max CHECK (max_days IS NULL OR max_days BETWEEN 1 AND 36500),
    CONSTRAINT ck_retention_bounds_order CHECK (min_days IS NULL OR max_days IS NULL OR min_days <= max_days)
);
INSERT INTO governance.retention_bounds (kind) VALUES ('CONVERSATION'), ('USAGE_RECORD');

-- One row per tenant, created when the owner first sets a period. NULL = keep for ever (the default). The bounds are checked by
-- the application when a period is set, because they can change later; the rows here are what the purge may act on.
CREATE TABLE governance.retention_policies (
    tenant_id         UUID         PRIMARY KEY REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    conversation_days INTEGER,
    usage_record_days INTEGER,
    version           BIGINT       NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by        UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT ck_retention_policies_conversation CHECK (conversation_days IS NULL OR conversation_days BETWEEN 1 AND 36500),
    CONSTRAINT ck_retention_policies_usage CHECK (usage_record_days IS NULL OR usage_record_days BETWEEN 1 AND 36500)
);

-- ---------------------------------------------------------------------------------------------------------------------
-- legal hold (E-10): per tenant. The row stays after the hold is lifted, so who placed and lifted it is known; the full history
-- is in the audit log (LEGAL_HOLD_PLACED, LEGAL_HOLD_LIFTED).
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE governance.legal_holds (
    tenant_id  UUID          PRIMARY KEY REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    active     BOOLEAN       NOT NULL,
    -- free text written by a person: kept short, and never copied into audit details
    reason     VARCHAR(500),
    placed_by  UUID          NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    placed_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    lifted_by  UUID          REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    lifted_at  TIMESTAMPTZ,
    version    BIGINT        NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ   NOT NULL DEFAULT now(),

    CONSTRAINT ck_legal_holds_reason CHECK (reason IS NULL OR (reason = btrim(reason) AND char_length(reason) BETWEEN 1 AND 500
        AND reason !~ '[[:cntrl:]]')),
    CONSTRAINT ck_legal_holds_state CHECK (
        (active AND lifted_by IS NULL AND lifted_at IS NULL)
        OR (NOT active AND lifted_by IS NOT NULL AND lifted_at IS NOT NULL))
);

-- The one question every delete and purge asks. SECURITY DEFINER on purpose: the answer must not depend on what the caller's
-- row-level security lets them see (a caller who sees no row would otherwise read "no hold" and fail open). It reads one
-- boolean and nothing else; the search path is fixed.
CREATE FUNCTION governance.legal_hold_active(p_tenant UUID) RETURNS BOOLEAN
    LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, governance
AS $$
    SELECT coalesce((SELECT h.active FROM governance.legal_holds h WHERE h.tenant_id = p_tenant), false)
$$;
REVOKE ALL ON FUNCTION governance.legal_hold_active(UUID) FROM PUBLIC;

-- ---------------------------------------------------------------------------------------------------------------------
-- permanent document deletion (E-11): a tombstone stays so that history, citations and audit still make sense
-- ---------------------------------------------------------------------------------------------------------------------
ALTER TABLE knowledge.documents
    ADD COLUMN deleted_by UUID REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    ADD COLUMN deleted_at TIMESTAMPTZ;

ALTER TABLE knowledge.documents DROP CONSTRAINT ck_documents_status;
ALTER TABLE knowledge.documents ADD CONSTRAINT ck_documents_status CHECK (status IN ('ACTIVE', 'ARCHIVED', 'DELETED'));
ALTER TABLE knowledge.documents DROP CONSTRAINT ck_documents_archive_columns;
ALTER TABLE knowledge.documents ADD CONSTRAINT ck_documents_archive_columns CHECK (
    (status = 'ACTIVE' AND archived_at IS NULL AND archived_by IS NULL AND deleted_at IS NULL AND deleted_by IS NULL)
    OR (status = 'ARCHIVED' AND archived_at IS NOT NULL AND archived_by IS NOT NULL AND deleted_at IS NULL AND deleted_by IS NULL)
    OR (status = 'DELETED' AND archived_at IS NOT NULL AND archived_by IS NOT NULL AND deleted_at IS NOT NULL AND deleted_by IS NOT NULL));

-- set when the stored file has been removed from object storage; the version row stays as history
ALTER TABLE knowledge.document_versions ADD COLUMN object_deleted_at TIMESTAMPTZ;

COMMENT ON COLUMN knowledge.documents.deleted_at IS 'Permanent deletion (EPIC-11): chunks, vectors and stored files are gone, the row stays as a tombstone.';

CREATE FUNCTION knowledge.guard_document_deletion() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status = 'DELETED' AND NEW.status <> 'DELETED' THEN
        RAISE EXCEPTION 'A deleted document cannot come back (%)', OLD.document_id USING ERRCODE = 'check_violation';
    END IF;
    IF OLD.status = 'DELETED' AND (NEW.current_version_id IS DISTINCT FROM OLD.current_version_id
                                   OR NEW.access_mode IS DISTINCT FROM OLD.access_mode) THEN
        RAISE EXCEPTION 'A deleted document cannot be changed (%)', OLD.document_id USING ERRCODE = 'check_violation';
    END IF;
    IF NEW.status = 'DELETED' AND OLD.status <> 'DELETED' THEN
        IF OLD.status <> 'ARCHIVED' THEN
            RAISE EXCEPTION 'Only an archived document can be deleted (%)', OLD.document_id USING ERRCODE = 'check_violation';
        END IF;
        IF governance.legal_hold_active(OLD.tenant_id) THEN
            RAISE EXCEPTION 'A legal hold is in force for this tenant (%)', OLD.tenant_id USING ERRCODE = 'check_violation';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_documents_guard_deletion BEFORE UPDATE ON knowledge.documents
    FOR EACH ROW EXECUTE FUNCTION knowledge.guard_document_deletion();

CREATE FUNCTION knowledge.guard_version_object_deletion() RETURNS trigger
    LANGUAGE plpgsql AS $$
DECLARE
    doc_status VARCHAR(20);
BEGIN
    IF OLD.object_deleted_at IS NOT NULL AND NEW.object_deleted_at IS DISTINCT FROM OLD.object_deleted_at THEN
        RAISE EXCEPTION 'The deletion of a stored file cannot be undone (%)', OLD.version_id USING ERRCODE = 'check_violation';
    END IF;
    IF NEW.object_deleted_at IS NOT NULL AND OLD.object_deleted_at IS NULL THEN
        SELECT status INTO doc_status FROM knowledge.documents WHERE tenant_id = OLD.tenant_id AND document_id = OLD.document_id;
        IF doc_status IS DISTINCT FROM 'DELETED' THEN
            RAISE EXCEPTION 'A stored file can only be marked deleted for a deleted document (%)', OLD.version_id USING ERRCODE = 'check_violation';
        END IF;
        IF governance.legal_hold_active(OLD.tenant_id) THEN
            RAISE EXCEPTION 'A legal hold is in force for this tenant (%)', OLD.tenant_id USING ERRCODE = 'check_violation';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_document_versions_guard_object_deletion BEFORE UPDATE ON knowledge.document_versions
    FOR EACH ROW EXECUTE FUNCTION knowledge.guard_version_object_deletion();

-- a deleted document is never readable, whatever its access rules say (defence in depth: the searches filter on status too)
CREATE OR REPLACE FUNCTION knowledge.readable_documents(p_tenant UUID, p_user UUID) RETURNS TABLE (document_id UUID)
    LANGUAGE sql STABLE AS $$
    SELECT d.document_id
    FROM knowledge.documents d
    WHERE d.tenant_id = p_tenant
      AND d.status <> 'DELETED'
      AND EXISTS (SELECT 1 FROM identity.tenant_users tu
                  WHERE tu.tenant_id = p_tenant AND tu.user_id = p_user AND tu.status = 'ACTIVE')
      AND (d.access_mode = 'TENANT'
           OR EXISTS (SELECT 1 FROM knowledge.document_acl a
                      WHERE a.tenant_id = d.tenant_id AND a.document_id = d.document_id
                        AND ((a.principal_type = 'USER' AND a.user_id = p_user)
                             OR (a.principal_type = 'DEPARTMENT' AND EXISTS (
                                    SELECT 1 FROM identity.user_departments ud
                                    WHERE ud.tenant_id = a.tenant_id AND ud.department_id = a.department_id
                                      AND ud.user_id = p_user)))))
$$;

-- ---------------------------------------------------------------------------------------------------------------------
-- usage records: append-only still, except that the retention job may delete rows (V31 limits which rows)
-- ---------------------------------------------------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION usage.reject_usage_record_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' AND current_setting('sp3.retention_job', true) = 'on' THEN
        RETURN OLD;
    END IF;
    RAISE EXCEPTION 'Usage records are append-only' USING ERRCODE = 'check_violation';
END;
$$;

-- ---------------------------------------------------------------------------------------------------------------------
-- housekeeping (E-12): an invitation can be deleted only 30 days after it expired
-- ---------------------------------------------------------------------------------------------------------------------
CREATE FUNCTION identity.guard_invitation_purge() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.expires_at > now() - interval '30 days' THEN
        RAISE EXCEPTION 'An invitation can be deleted only 30 days after it expired' USING ERRCODE = 'check_violation';
    END IF;
    RETURN OLD;
END;
$$;

CREATE TRIGGER trg_invitations_guard_purge BEFORE DELETE ON identity.invitations
    FOR EACH ROW EXECUTE FUNCTION identity.guard_invitation_purge();
