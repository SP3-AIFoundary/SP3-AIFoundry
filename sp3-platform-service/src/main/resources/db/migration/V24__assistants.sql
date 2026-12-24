-- EPIC-08 / V24: assistants, their versions, knowledge-base links, access policy, and the rule that says who may use one.
--
-- Decisions H-01..H-14 (approved as defaults). Meaning, in plain words:
--   * An assistant has an editable DRAFT version and immutable PUBLISHED / SUPERSEDED versions (H-02). At most one of each
--     draft and published version exists per assistant. Published versions are never changed (database trigger).
--   * Users may use a PUBLISHED assistant when they are active members with TENANT_ASSISTANT_USE and the assistant is open to
--     ALL, or one of their roles or departments is listed (H-03). Assistants are never deleted, only ARCHIVED (H-11).
--   * Owners and admins get no automatic use of a RESTRICTED assistant (H-05).
--   * Who may *use* an assistant is separate from which documents may be read: document rules (EPIC-07) still apply (BR-005).
-- Small addition to an EPIC-03 table: a UNIQUE (tenant_id, config_id) key on ai_model.tenant_model_configs so that a version
-- can only point at a model configuration of its own tenant (composite foreign key). It changes no data and no behaviour.

CREATE SCHEMA IF NOT EXISTS assistant;

ALTER TABLE ai_model.tenant_model_configs
    ADD CONSTRAINT uq_tenant_model_configs_tenant_config UNIQUE (tenant_id, config_id);

-- ---------------------------------------------------------------------------------------------------------------------
-- assistants
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE assistant.assistants (
    assistant_id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id             UUID         NOT NULL REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    name                  VARCHAR(100) NOT NULL,
    description           TEXT,
    status                VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
    -- the PUBLISHED version that users get; NULL until the first publish
    current_version_id    UUID,
    -- what an archived assistant returns to on restore
    status_before_archive VARCHAR(20),
    access_mode           VARCHAR(20)  NOT NULL DEFAULT 'ALL',
    created_by            UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by            UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    archived_by           UUID         REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    archived_at           TIMESTAMPTZ,
    version               BIGINT       NOT NULL DEFAULT 0,

    CONSTRAINT uq_assistants_tenant_assistant UNIQUE (tenant_id, assistant_id),
    CONSTRAINT ck_assistants_name CHECK (name = btrim(name) AND char_length(name) BETWEEN 1 AND 100 AND name !~ '[[:cntrl:]]'),
    CONSTRAINT ck_assistants_description CHECK (description IS NULL OR char_length(description) <= 500),
    CONSTRAINT ck_assistants_status CHECK (status IN ('DRAFT', 'PUBLISHED', 'ARCHIVED')),
    CONSTRAINT ck_assistants_access_mode CHECK (access_mode IN ('ALL', 'RESTRICTED')),
    CONSTRAINT ck_assistants_state CHECK (
        (status = 'DRAFT'     AND current_version_id IS NULL     AND status_before_archive IS NULL)
        OR (status = 'PUBLISHED' AND current_version_id IS NOT NULL AND status_before_archive IS NULL)
        OR (status = 'ARCHIVED'  AND status_before_archive IN ('DRAFT', 'PUBLISHED')
            AND ((status_before_archive = 'PUBLISHED') = (current_version_id IS NOT NULL)))),
    CONSTRAINT ck_assistants_archive_columns CHECK (
        (status = 'ARCHIVED' AND archived_at IS NOT NULL AND archived_by IS NOT NULL)
        OR (status <> 'ARCHIVED' AND archived_at IS NULL AND archived_by IS NULL))
);

CREATE UNIQUE INDEX uq_assistants_tenant_name ON assistant.assistants (tenant_id, lower(name));
CREATE INDEX idx_assistants_tenant_status ON assistant.assistants (tenant_id, status, lower(name));

CREATE TRIGGER trg_assistants_set_updated_at
    BEFORE UPDATE ON assistant.assistants
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

COMMENT ON TABLE assistant.assistants IS 'Assistants of one tenant (EPIC-08). Never deleted, only archived.';

-- ---------------------------------------------------------------------------------------------------------------------
-- versions
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE assistant.assistant_versions (
    version_id        UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         UUID          NOT NULL,
    assistant_id      UUID          NOT NULL,
    version_number    INTEGER       NOT NULL,
    state             VARCHAR(20)   NOT NULL DEFAULT 'DRAFT',
    instructions      TEXT          NOT NULL DEFAULT '',
    model_config_id   UUID,
    max_output_tokens INTEGER,
    temperature       NUMERIC(3, 2),
    retrieval_limit   INTEGER       NOT NULL DEFAULT 8,
    min_similarity    NUMERIC(4, 3),
    abstain_message   TEXT,
    created_by        UUID          NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_by        UUID          NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    updated_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    published_by      UUID          REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    published_at      TIMESTAMPTZ,

    CONSTRAINT uq_assistant_versions_number UNIQUE (tenant_id, assistant_id, version_number),
    CONSTRAINT uq_assistant_versions_assistant_version UNIQUE (tenant_id, assistant_id, version_id),
    CONSTRAINT uq_assistant_versions_tenant_version UNIQUE (tenant_id, version_id),
    CONSTRAINT fk_assistant_versions_assistant FOREIGN KEY (tenant_id, assistant_id)
        REFERENCES assistant.assistants (tenant_id, assistant_id) ON DELETE RESTRICT,
    -- a model configuration of the same tenant (a configuration of another tenant cannot be linked)
    CONSTRAINT fk_assistant_versions_model FOREIGN KEY (tenant_id, model_config_id)
        REFERENCES ai_model.tenant_model_configs (tenant_id, config_id) ON DELETE RESTRICT,
    CONSTRAINT ck_assistant_versions_number CHECK (version_number >= 1),
    CONSTRAINT ck_assistant_versions_state CHECK (state IN ('DRAFT', 'PUBLISHED', 'SUPERSEDED')),
    CONSTRAINT ck_assistant_versions_instructions CHECK (char_length(instructions) <= 4000),
    CONSTRAINT ck_assistant_versions_max_output CHECK (max_output_tokens IS NULL OR max_output_tokens BETWEEN 1 AND 100000),
    CONSTRAINT ck_assistant_versions_temperature CHECK (temperature IS NULL OR temperature BETWEEN 0 AND 1),
    CONSTRAINT ck_assistant_versions_limit CHECK (retrieval_limit BETWEEN 1 AND 20),
    CONSTRAINT ck_assistant_versions_similarity CHECK (min_similarity IS NULL OR min_similarity BETWEEN 0 AND 1),
    CONSTRAINT ck_assistant_versions_abstain CHECK (abstain_message IS NULL OR (char_length(abstain_message) BETWEEN 1 AND 500)),
    -- required configuration is present once a version has been published
    CONSTRAINT ck_assistant_versions_complete CHECK (
        state = 'DRAFT'
        OR (model_config_id IS NOT NULL AND btrim(instructions) <> '' AND published_at IS NOT NULL AND published_by IS NOT NULL)),
    CONSTRAINT ck_assistant_versions_draft_unpublished CHECK (state <> 'DRAFT' OR (published_at IS NULL AND published_by IS NULL))
);

-- at most one draft and one published version per assistant
CREATE UNIQUE INDEX uq_assistant_versions_one_draft ON assistant.assistant_versions (tenant_id, assistant_id) WHERE state = 'DRAFT';
CREATE UNIQUE INDEX uq_assistant_versions_one_published ON assistant.assistant_versions (tenant_id, assistant_id) WHERE state = 'PUBLISHED';

CREATE TRIGGER trg_assistant_versions_set_updated_at
    BEFORE UPDATE ON assistant.assistant_versions
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

-- Defence in depth for "published versions are history": no code path can change them, whatever the service does.
-- The only change allowed is PUBLISHED -> SUPERSEDED (nothing else changes) and the draft's own publication.
CREATE FUNCTION assistant.protect_published_version() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.state <> 'DRAFT' THEN
            RAISE EXCEPTION 'A published version cannot be deleted (version %)', OLD.version_id USING ERRCODE = 'check_violation';
        END IF;
        RETURN OLD;
    END IF;
    IF OLD.state = 'DRAFT' THEN
        RETURN NEW;
    END IF;
    IF OLD.state = 'PUBLISHED' AND NEW.state = 'SUPERSEDED'
       AND NEW.tenant_id = OLD.tenant_id AND NEW.assistant_id = OLD.assistant_id AND NEW.version_number = OLD.version_number
       AND NEW.instructions = OLD.instructions AND NEW.model_config_id IS NOT DISTINCT FROM OLD.model_config_id
       AND NEW.max_output_tokens IS NOT DISTINCT FROM OLD.max_output_tokens AND NEW.temperature IS NOT DISTINCT FROM OLD.temperature
       AND NEW.retrieval_limit = OLD.retrieval_limit AND NEW.min_similarity IS NOT DISTINCT FROM OLD.min_similarity
       AND NEW.abstain_message IS NOT DISTINCT FROM OLD.abstain_message AND NEW.created_by = OLD.created_by
       AND NEW.created_at = OLD.created_at AND NEW.published_by IS NOT DISTINCT FROM OLD.published_by
       AND NEW.published_at IS NOT DISTINCT FROM OLD.published_at THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'A published version cannot be changed (version %)', OLD.version_id USING ERRCODE = 'check_violation';
END;
$$;

CREATE TRIGGER trg_assistant_versions_protect
    BEFORE UPDATE OR DELETE ON assistant.assistant_versions
    FOR EACH ROW EXECUTE FUNCTION assistant.protect_published_version();

COMMENT ON TABLE assistant.assistant_versions IS 'Configuration of an assistant at one point in time. DRAFT is editable; PUBLISHED and SUPERSEDED are history.';

-- the pointer to the live version (added after the versions table exists; checked at commit so publish can move it)
ALTER TABLE assistant.assistants
    ADD CONSTRAINT fk_assistants_current_version FOREIGN KEY (tenant_id, assistant_id, current_version_id)
        REFERENCES assistant.assistant_versions (tenant_id, assistant_id, version_id)
        DEFERRABLE INITIALLY DEFERRED;

CREATE FUNCTION assistant.require_published_current() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.current_version_id IS NOT NULL AND
       (SELECT v.state FROM assistant.assistant_versions v
        WHERE v.tenant_id = NEW.tenant_id AND v.assistant_id = NEW.assistant_id AND v.version_id = NEW.current_version_id) IS DISTINCT FROM 'PUBLISHED' THEN
        RAISE EXCEPTION 'The current version of an assistant must be PUBLISHED (assistant %)', NEW.assistant_id USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_assistants_current_published
    BEFORE INSERT OR UPDATE OF current_version_id ON assistant.assistants
    FOR EACH ROW EXECUTE FUNCTION assistant.require_published_current();

-- ---------------------------------------------------------------------------------------------------------------------
-- knowledge bases of a version
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE assistant.assistant_version_knowledge_bases (
    tenant_id UUID        NOT NULL,
    version_id UUID       NOT NULL,
    kb_id      UUID       NOT NULL,
    added_at   TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT pk_assistant_version_kbs PRIMARY KEY (version_id, kb_id),
    CONSTRAINT fk_assistant_version_kbs_version FOREIGN KEY (tenant_id, version_id)
        REFERENCES assistant.assistant_versions (tenant_id, version_id) ON DELETE CASCADE,
    -- a knowledge base of the same tenant; RESTRICT: archiving is the only way to retire one
    CONSTRAINT fk_assistant_version_kbs_kb FOREIGN KEY (tenant_id, kb_id)
        REFERENCES knowledge.knowledge_bases (tenant_id, kb_id) ON DELETE RESTRICT
);

CREATE INDEX idx_assistant_version_kbs_kb ON assistant.assistant_version_knowledge_bases (tenant_id, kb_id);

-- only a draft can change its list; at most 10 bases (H-07)
CREATE FUNCTION assistant.guard_version_knowledge_bases() RETURNS trigger
    LANGUAGE plpgsql AS $$
DECLARE
    v_state VARCHAR(20);
    v_count INTEGER;
BEGIN
    IF TG_OP = 'DELETE' THEN
        SELECT state INTO v_state FROM assistant.assistant_versions WHERE tenant_id = OLD.tenant_id AND version_id = OLD.version_id;
        -- no parent row left means the draft itself is being deleted (cascade)
        IF v_state IS NOT NULL AND v_state <> 'DRAFT' THEN
            RAISE EXCEPTION 'The knowledge bases of a published version cannot be changed' USING ERRCODE = 'check_violation';
        END IF;
        RETURN OLD;
    END IF;
    SELECT state INTO v_state FROM assistant.assistant_versions WHERE tenant_id = NEW.tenant_id AND version_id = NEW.version_id;
    IF v_state IS DISTINCT FROM 'DRAFT' THEN
        RAISE EXCEPTION 'The knowledge bases of a published version cannot be changed' USING ERRCODE = 'check_violation';
    END IF;
    SELECT count(*) INTO v_count FROM assistant.assistant_version_knowledge_bases WHERE version_id = NEW.version_id;
    IF v_count >= 10 THEN
        RAISE EXCEPTION 'An assistant can use at most 10 knowledge bases' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_assistant_version_kbs_guard
    BEFORE INSERT OR DELETE ON assistant.assistant_version_knowledge_bases
    FOR EACH ROW EXECUTE FUNCTION assistant.guard_version_knowledge_bases();

-- ---------------------------------------------------------------------------------------------------------------------
-- access policy (assistant level, effective at once, audited by the application: H-03)
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE assistant.assistant_access (
    acl_id         UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id      UUID        NOT NULL,
    assistant_id   UUID        NOT NULL,
    principal_type VARCHAR(20) NOT NULL,
    role_id        UUID,
    role_scope     VARCHAR(20) NOT NULL DEFAULT 'TENANT',
    department_id  UUID,
    created_by     UUID        NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT ck_assistant_access_scope CHECK (role_scope = 'TENANT'),
    CONSTRAINT ck_assistant_access_principal CHECK (
        (principal_type = 'ROLE'       AND role_id IS NOT NULL AND department_id IS NULL)
        OR (principal_type = 'DEPARTMENT' AND department_id IS NOT NULL AND role_id IS NULL)),
    CONSTRAINT fk_assistant_access_assistant FOREIGN KEY (tenant_id, assistant_id)
        REFERENCES assistant.assistants (tenant_id, assistant_id) ON DELETE RESTRICT,
    CONSTRAINT fk_assistant_access_role FOREIGN KEY (role_id, role_scope)
        REFERENCES identity.roles (role_id, scope) ON DELETE RESTRICT,
    -- RESTRICT on purpose: a department that still decides who may use an assistant cannot be deleted
    CONSTRAINT fk_assistant_access_department FOREIGN KEY (tenant_id, department_id)
        REFERENCES identity.departments (tenant_id, department_id) ON DELETE RESTRICT
);

CREATE UNIQUE INDEX uq_assistant_access_role ON assistant.assistant_access (tenant_id, assistant_id, role_id) WHERE principal_type = 'ROLE';
CREATE UNIQUE INDEX uq_assistant_access_department ON assistant.assistant_access (tenant_id, assistant_id, department_id) WHERE principal_type = 'DEPARTMENT';
CREATE INDEX idx_assistant_access_department ON assistant.assistant_access (tenant_id, department_id) WHERE department_id IS NOT NULL;

CREATE FUNCTION assistant.require_restricted_assistant() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF (SELECT access_mode FROM assistant.assistants WHERE tenant_id = NEW.tenant_id AND assistant_id = NEW.assistant_id) IS DISTINCT FROM 'RESTRICTED' THEN
        RAISE EXCEPTION 'The assistant must be RESTRICTED before access rows are added (assistant %)', NEW.assistant_id USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_assistant_access_restricted
    BEFORE INSERT ON assistant.assistant_access
    FOR EACH ROW EXECUTE FUNCTION assistant.require_restricted_assistant();

-- ---------------------------------------------------------------------------------------------------------------------
-- THE rule for who may use an assistant (H-03, H-05). Fails closed: a NULL user, a user who is not an ACTIVE member of the
-- tenant, a user without TENANT_ASSISTANT_USE, an assistant that is not PUBLISHED, or a RESTRICTED assistant without a matching
-- row give no row. Set-returning SQL so that PostgreSQL folds it into the calling query (as knowledge.readable_documents).
-- SECURITY INVOKER: runs with the caller's row-level security, so it only ever sees the caller's tenant.
-- ---------------------------------------------------------------------------------------------------------------------
CREATE FUNCTION assistant.usable_assistants(p_tenant UUID, p_user UUID) RETURNS TABLE (assistant_id UUID)
    LANGUAGE sql STABLE AS $$
    SELECT a.assistant_id
    FROM assistant.assistants a
    WHERE a.tenant_id = p_tenant
      AND a.status = 'PUBLISHED'
      AND EXISTS (SELECT 1 FROM identity.tenant_users tu
                  WHERE tu.tenant_id = p_tenant AND tu.user_id = p_user AND tu.status = 'ACTIVE')
      AND EXISTS (SELECT 1 FROM identity.user_roles ur
                  JOIN identity.role_permissions rp ON rp.role_id = ur.role_id
                  JOIN identity.permissions p ON p.permission_id = rp.permission_id
                  WHERE ur.tenant_id = p_tenant AND ur.user_id = p_user AND p.code = 'TENANT_ASSISTANT_USE')
      AND (a.access_mode = 'ALL'
           OR EXISTS (SELECT 1 FROM assistant.assistant_access x
                      WHERE x.tenant_id = a.tenant_id AND x.assistant_id = a.assistant_id
                        AND ((x.principal_type = 'ROLE' AND EXISTS (
                                  SELECT 1 FROM identity.user_roles ur2
                                  WHERE ur2.tenant_id = x.tenant_id AND ur2.user_id = p_user AND ur2.role_id = x.role_id))
                             OR (x.principal_type = 'DEPARTMENT' AND EXISTS (
                                  SELECT 1 FROM identity.user_departments ud
                                  WHERE ud.tenant_id = x.tenant_id AND ud.department_id = x.department_id AND ud.user_id = p_user)))))
$$;

CREATE FUNCTION assistant.can_use_assistant(p_tenant UUID, p_assistant UUID, p_user UUID) RETURNS BOOLEAN
    LANGUAGE sql STABLE AS $$
    SELECT EXISTS (SELECT 1 FROM assistant.usable_assistants(p_tenant, p_user) u WHERE u.assistant_id = p_assistant)
$$;

COMMENT ON FUNCTION assistant.usable_assistants(UUID, UUID) IS 'The one rule for who may use which assistant (EPIC-08). Fails closed.';
COMMENT ON FUNCTION assistant.can_use_assistant(UUID, UUID, UUID) IS 'Single-assistant form of usable_assistants.';
