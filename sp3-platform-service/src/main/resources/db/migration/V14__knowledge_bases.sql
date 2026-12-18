-- EPIC-04 / V14: knowledge bases (FR-KB-001, FR-KB-002). Schema knowledge.
-- Based on DATABASE.md and DATABASE_DDL_STARTER.md with these approved decisions (EPIC-04-analysis-and-plan.md section 5):
--   C-04 lifecycle is ACTIVE or ARCHIVED, archive is reversible; rows are never deleted (the runtime role has no DELETE).
--   C-05 names are unique per tenant ignoring case, across active AND archived knowledge bases, so a restore never collides.
--   C-06 an archived knowledge base cannot be edited; it must be restored first.
--   C-07 knowledge bases are created and changed only while the tenant is ACTIVE.
--   C-08 name 1..200 characters, stored trimmed, no control characters; description at most 2000 characters.
--   C-11 optimistic locking with a version column.
-- Unicode normalisation (NFC) of names is done by the application: it cannot be enforced portably here because it needs a
-- UTF-8 database. UNIQUE (tenant_id, kb_id) lets later tables reference a knowledge base together with its tenant.

CREATE SCHEMA IF NOT EXISTS knowledge;

CREATE TABLE knowledge.knowledge_bases (
    kb_id       UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id   UUID         NOT NULL REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    name        VARCHAR(200) NOT NULL,
    description TEXT,
    status      VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    created_by  UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by  UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    archived_by UUID         REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    archived_at TIMESTAMPTZ,
    version     BIGINT       NOT NULL DEFAULT 0,

    CONSTRAINT uq_knowledge_bases_tenant_kb UNIQUE (tenant_id, kb_id),
    CONSTRAINT ck_knowledge_bases_name_trimmed CHECK (name = btrim(name) AND char_length(name) BETWEEN 1 AND 200),
    CONSTRAINT ck_knowledge_bases_name_plain CHECK (name !~ '[[:cntrl:]]'),
    CONSTRAINT ck_knowledge_bases_description_length CHECK (description IS NULL OR char_length(description) <= 2000),
    CONSTRAINT ck_knowledge_bases_status CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    CONSTRAINT ck_knowledge_bases_archive_columns CHECK (
        (status = 'ARCHIVED' AND archived_at IS NOT NULL AND archived_by IS NOT NULL)
        OR (status = 'ACTIVE' AND archived_at IS NULL AND archived_by IS NULL))
);

CREATE UNIQUE INDEX uq_knowledge_bases_tenant_name ON knowledge.knowledge_bases (tenant_id, lower(name));
CREATE INDEX idx_knowledge_bases_tenant_status_name ON knowledge.knowledge_bases (tenant_id, status, lower(name));

COMMENT ON TABLE knowledge.knowledge_bases IS 'Tenant knowledge bases (FR-KB-001, FR-KB-002). Archived, never deleted.';

CREATE TRIGGER trg_knowledge_bases_set_updated_at
    BEFORE UPDATE ON knowledge.knowledge_bases
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

CREATE FUNCTION knowledge.reject_kb_identity_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.kb_id IS DISTINCT FROM OLD.kb_id
       OR NEW.tenant_id IS DISTINCT FROM OLD.tenant_id
       OR NEW.created_by IS DISTINCT FROM OLD.created_by
       OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'The identity, tenant and creation details of a knowledge base are immutable (%)', OLD.kb_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_knowledge_bases_identity_immutable
    BEFORE UPDATE ON knowledge.knowledge_bases
    FOR EACH ROW EXECUTE FUNCTION knowledge.reject_kb_identity_change();

-- C-06: while a knowledge base stays ARCHIVED its name and description cannot change.
CREATE FUNCTION knowledge.reject_archived_kb_edit() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status = 'ARCHIVED' AND NEW.status = 'ARCHIVED'
       AND (NEW.name IS DISTINCT FROM OLD.name OR NEW.description IS DISTINCT FROM OLD.description) THEN
        RAISE EXCEPTION 'An archived knowledge base cannot be edited (%)', OLD.kb_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_knowledge_bases_archived_readonly
    BEFORE UPDATE ON knowledge.knowledge_bases
    FOR EACH ROW EXECUTE FUNCTION knowledge.reject_archived_kb_edit();

-- C-07: writes are accepted only while the tenant is ACTIVE.
CREATE FUNCTION knowledge.require_active_tenant() RETURNS trigger
    LANGUAGE plpgsql AS $$
DECLARE
    tenant_status VARCHAR(30);
BEGIN
    SELECT status INTO tenant_status FROM platform.tenants WHERE tenant_id = NEW.tenant_id;
    IF tenant_status IS DISTINCT FROM 'ACTIVE' THEN
        RAISE EXCEPTION 'Knowledge bases can only be changed while the tenant is ACTIVE'
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_knowledge_bases_active_tenant
    BEFORE INSERT OR UPDATE ON knowledge.knowledge_bases
    FOR EACH ROW EXECUTE FUNCTION knowledge.require_active_tenant();
