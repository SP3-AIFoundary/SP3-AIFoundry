-- EPIC-07 / V22: departments, per-document access lists, and the single rule that says who may read a document.
--
-- Decisions G-01..G-12 (approved as defaults). Meaning, in plain words:
--   * A document is either TENANT (everyone in the tenant who has TENANT_DOC_READ may read it; today's behaviour for every
--     existing document) or RESTRICTED (only the users and department members listed in document_acl).
--   * A RESTRICTED document with no rows is readable by nobody (fails closed). It never turns public by itself.
--   * No deny rules. One permission, READ. Managing documents stays with TENANT_DOC_MANAGE.
--   * Owners and admins get no automatic read access to a RESTRICTED document (G-03).
-- Small refinement of G-02: the plan said "no rows = whole tenant, rows = restricted". An explicit access_mode column gives
-- the same visible behaviour but cannot flip to public by accident when the last row of a list is removed.
-- The data model of the documents names the ACL columns principal_type and principal_id. Here principal_id is split into
-- user_id and department_id so that each one has a real foreign key (a polymorphic id could point at another tenant's row).

-- ---------------------------------------------------------------------------------------------------------------------
-- departments and their members
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE identity.departments (
    department_id UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id     UUID         NOT NULL REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    name          VARCHAR(100) NOT NULL,
    description   TEXT,
    created_by    UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by    UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version       BIGINT       NOT NULL DEFAULT 0,

    CONSTRAINT uq_departments_tenant_department UNIQUE (tenant_id, department_id),
    CONSTRAINT ck_departments_name CHECK (name = btrim(name) AND char_length(name) BETWEEN 1 AND 100 AND name !~ '[[:cntrl:]]'),
    CONSTRAINT ck_departments_description CHECK (description IS NULL OR char_length(description) <= 500)
);

CREATE UNIQUE INDEX uq_departments_tenant_name ON identity.departments (tenant_id, lower(name));

CREATE TRIGGER trg_departments_set_updated_at
    BEFORE UPDATE ON identity.departments
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

COMMENT ON TABLE identity.departments IS 'Named groups of users of one tenant (EPIC-07). Used to restrict documents.';

CREATE TABLE identity.user_departments (
    tenant_id     UUID        NOT NULL,
    user_id       UUID        NOT NULL,
    department_id UUID        NOT NULL,
    added_by      UUID        NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    added_at      TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT pk_user_departments PRIMARY KEY (tenant_id, user_id, department_id),
    CONSTRAINT fk_user_departments_member FOREIGN KEY (tenant_id, user_id)
        REFERENCES identity.tenant_users (tenant_id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_user_departments_department FOREIGN KEY (tenant_id, department_id)
        REFERENCES identity.departments (tenant_id, department_id) ON DELETE CASCADE
);

CREATE INDEX idx_user_departments_department ON identity.user_departments (tenant_id, department_id);

COMMENT ON TABLE identity.user_departments IS 'Members of a department. Both keys carry the tenant, so a user or department of another tenant cannot be linked.';

-- ---------------------------------------------------------------------------------------------------------------------
-- document access
-- ---------------------------------------------------------------------------------------------------------------------
ALTER TABLE knowledge.documents
    ADD COLUMN access_mode VARCHAR(20) NOT NULL DEFAULT 'TENANT',
    ADD CONSTRAINT ck_documents_access_mode CHECK (access_mode IN ('TENANT', 'RESTRICTED'));

COMMENT ON COLUMN knowledge.documents.access_mode IS 'TENANT: every reader of the tenant. RESTRICTED: only the principals in document_acl (nobody when the list is empty).';

CREATE TABLE knowledge.document_acl (
    acl_id         UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id      UUID        NOT NULL,
    document_id    UUID        NOT NULL,
    principal_type VARCHAR(20) NOT NULL,
    user_id        UUID,
    department_id  UUID,
    permission     VARCHAR(20) NOT NULL DEFAULT 'READ',
    created_by     UUID        NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT ck_document_acl_permission CHECK (permission = 'READ'),
    CONSTRAINT ck_document_acl_principal CHECK (
        (principal_type = 'USER'       AND user_id IS NOT NULL AND department_id IS NULL)
        OR (principal_type = 'DEPARTMENT' AND department_id IS NOT NULL AND user_id IS NULL)),
    CONSTRAINT fk_document_acl_document FOREIGN KEY (tenant_id, document_id)
        REFERENCES knowledge.documents (tenant_id, document_id) ON DELETE RESTRICT,
    -- a user must be a member of the same tenant
    CONSTRAINT fk_document_acl_user FOREIGN KEY (tenant_id, user_id)
        REFERENCES identity.tenant_users (tenant_id, user_id) ON DELETE RESTRICT,
    -- RESTRICT on purpose: a department that still protects a document cannot be deleted, otherwise the document would lose
    -- its only reader group (or worse, be misread as public)
    CONSTRAINT fk_document_acl_department FOREIGN KEY (tenant_id, department_id)
        REFERENCES identity.departments (tenant_id, department_id) ON DELETE RESTRICT
);

CREATE UNIQUE INDEX uq_document_acl_user ON knowledge.document_acl (tenant_id, document_id, user_id) WHERE principal_type = 'USER';
CREATE UNIQUE INDEX uq_document_acl_department ON knowledge.document_acl (tenant_id, document_id, department_id) WHERE principal_type = 'DEPARTMENT';
CREATE INDEX idx_document_acl_user ON knowledge.document_acl (tenant_id, user_id) WHERE user_id IS NOT NULL;
CREATE INDEX idx_document_acl_department ON knowledge.document_acl (tenant_id, department_id) WHERE department_id IS NOT NULL;

COMMENT ON TABLE knowledge.document_acl IS 'Who may read a RESTRICTED document (EPIC-07). Replaced as a whole by the application; no UPDATE right.';

-- Rows only make sense on a RESTRICTED document: set the mode first, then add the rows.
CREATE FUNCTION knowledge.require_restricted_document() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF (SELECT access_mode FROM knowledge.documents WHERE tenant_id = NEW.tenant_id AND document_id = NEW.document_id) IS DISTINCT FROM 'RESTRICTED' THEN
        RAISE EXCEPTION 'The document must be RESTRICTED before access rows are added (document %)', NEW.document_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_document_acl_restricted
    BEFORE INSERT ON knowledge.document_acl
    FOR EACH ROW EXECUTE FUNCTION knowledge.require_restricted_document();

-- ---------------------------------------------------------------------------------------------------------------------
-- THE rule. Every list, detail and search uses it so that they cannot disagree (G-02, G-03, G-08).
-- readable_documents(tenant, user) returns the ids of the documents that the user may read. It is a set-returning SQL function
-- on purpose: PostgreSQL folds it into the calling query as a subquery, so the search joins to it once instead of calling a
-- function for every chunk. can_read_document answers the same question for one document and is defined on top of it.
-- SECURITY INVOKER: it runs with the caller's row-level security, so it only ever sees the caller's tenant.
-- Fails closed: a NULL user, a user who is not an ACTIVE member of the tenant, an unknown tenant or document, or a RESTRICTED
-- document without a matching row give no row (false).
-- ---------------------------------------------------------------------------------------------------------------------
CREATE FUNCTION knowledge.readable_documents(p_tenant UUID, p_user UUID) RETURNS TABLE (document_id UUID)
    LANGUAGE sql STABLE AS $$
    SELECT d.document_id
    FROM knowledge.documents d
    WHERE d.tenant_id = p_tenant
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

CREATE FUNCTION knowledge.can_read_document(p_tenant UUID, p_document UUID, p_user UUID) RETURNS BOOLEAN
    LANGUAGE sql STABLE AS $$
    SELECT EXISTS (SELECT 1 FROM knowledge.readable_documents(p_tenant, p_user) r WHERE r.document_id = p_document)
$$;

COMMENT ON FUNCTION knowledge.readable_documents(UUID, UUID) IS 'The one rule for document-level read access (EPIC-07). Fails closed.';
COMMENT ON FUNCTION knowledge.can_read_document(UUID, UUID, UUID) IS 'Single-document form of readable_documents.';
