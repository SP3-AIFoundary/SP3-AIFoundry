-- EPIC-03 / V11: AI model registry (FR-MOD-001, FR-MOD-003, FR-MOD-004, FR-MOD-006). Schema ai_model.
-- Based on DATABASE.md (ai_model) with these approved or proposed decisions (EPIC-03-analysis-and-plan.md section 6):
--   B-02 secrets are stored as REFERENCES only, never as values; the reference format is enforced below so that a
--        pasted API key is rejected by the database itself.
--   B-04 keys are platform-wide for now (tenant_id must be NULL; a later migration relaxes the check).
--   B-05 a tenant may use a model only through an explicit row in tenant_model_configs (no row = no access).
--   B-08 no models, providers or prices are seeded: administrators enter them.
--   B-09 resilience settings are per provider with conservative defaults (to be confirmed).
--   B-10 a provider can only become ACTIVE after an administrator has recorded an approval.
--   capabilities are typed columns (not the capabilities_json of the starter) so that every rule can be enforced here.
-- Actor columns reference identity.users, like platform.tenants after V8. Rows are never deleted: DISABLED is the end state.

CREATE SCHEMA IF NOT EXISTS ai_model;

CREATE TABLE ai_model.model_providers (
    provider_id                  UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    code                         VARCHAR(30)  NOT NULL,
    name                         VARCHAR(100) NOT NULL,
    status                       VARCHAR(20)  NOT NULL DEFAULT 'DISABLED',
    connect_timeout_ms           INTEGER      NOT NULL DEFAULT 5000,
    read_timeout_ms              INTEGER      NOT NULL DEFAULT 60000,
    max_retries                  INTEGER      NOT NULL DEFAULT 2,
    breaker_failure_rate_percent INTEGER      NOT NULL DEFAULT 50,
    breaker_open_seconds         INTEGER      NOT NULL DEFAULT 30,
    approved_by                  UUID         REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    approved_at                  TIMESTAMPTZ,
    approval_note                TEXT,
    created_at                   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at                   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by                   UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    updated_by                   UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    version                      BIGINT       NOT NULL DEFAULT 0,

    CONSTRAINT uq_model_providers_code UNIQUE (code),
    CONSTRAINT ck_model_providers_code_format CHECK (code ~ '^[A-Z][A-Z0-9_]{1,29}$'),
    CONSTRAINT ck_model_providers_name_not_blank CHECK (char_length(btrim(name)) > 0),
    CONSTRAINT ck_model_providers_status CHECK (status IN ('ACTIVE', 'DISABLED')),
    CONSTRAINT ck_model_providers_connect_timeout CHECK (connect_timeout_ms BETWEEN 100 AND 60000),
    CONSTRAINT ck_model_providers_read_timeout CHECK (read_timeout_ms BETWEEN 1000 AND 300000),
    CONSTRAINT ck_model_providers_max_retries CHECK (max_retries BETWEEN 0 AND 5),
    CONSTRAINT ck_model_providers_breaker_rate CHECK (breaker_failure_rate_percent BETWEEN 1 AND 100),
    CONSTRAINT ck_model_providers_breaker_open CHECK (breaker_open_seconds BETWEEN 1 AND 600),
    CONSTRAINT ck_model_providers_approval_pair CHECK ((approved_by IS NULL) = (approved_at IS NULL)),
    CONSTRAINT ck_model_providers_active_is_approved CHECK (status <> 'ACTIVE' OR approved_by IS NOT NULL),
    CONSTRAINT ck_model_providers_note_length CHECK (approval_note IS NULL OR char_length(approval_note) <= 2000)
);

COMMENT ON TABLE ai_model.model_providers IS 'Approved AI providers (FR-MOD-001). OPENAI and GEMINI are the first; none is seeded.';
COMMENT ON COLUMN ai_model.model_providers.approved_by IS 'Platform administrator who recorded approval of the provider terms, residency and retention (B-10).';

CREATE TRIGGER trg_model_providers_set_updated_at
    BEFORE UPDATE ON ai_model.model_providers
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

CREATE FUNCTION ai_model.reject_provider_code_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.code IS DISTINCT FROM OLD.code THEN
        RAISE EXCEPTION 'The provider code is immutable (provider %)', OLD.provider_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_model_providers_code_immutable
    BEFORE UPDATE ON ai_model.model_providers
    FOR EACH ROW EXECUTE FUNCTION ai_model.reject_provider_code_change();

CREATE TABLE ai_model.model_catalog (
    model_id                   UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    provider_id                UUID          NOT NULL REFERENCES ai_model.model_providers (provider_id) ON DELETE RESTRICT,
    -- The provider's own identifier for the model, sent to the provider API.
    model_code                 VARCHAR(200)  NOT NULL,
    display_name               VARCHAR(200)  NOT NULL,
    status                     VARCHAR(20)   NOT NULL DEFAULT 'DISABLED',
    supports_chat              BOOLEAN       NOT NULL DEFAULT FALSE,
    supports_embedding         BOOLEAN       NOT NULL DEFAULT FALSE,
    supports_streaming         BOOLEAN       NOT NULL DEFAULT FALSE,
    supports_structured_output BOOLEAN       NOT NULL DEFAULT FALSE,
    context_window_tokens      INTEGER,
    max_output_tokens          INTEGER,
    embedding_dimensions       INTEGER,
    -- Administrator-entered estimates (FR-MOD-005 says "estimated cost"). Nothing is seeded or assumed.
    input_price_per_million    NUMERIC(14,6),
    output_price_per_million   NUMERIC(14,6),
    price_currency             CHAR(3),
    price_as_of                DATE,
    notes                      TEXT,
    created_at                 TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at                 TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by                 UUID          NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    updated_by                 UUID          NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    version                    BIGINT        NOT NULL DEFAULT 0,

    CONSTRAINT uq_model_catalog_provider_model UNIQUE (provider_id, model_code),
    CONSTRAINT ck_model_catalog_model_code_format CHECK (model_code ~ '^[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}$'),
    CONSTRAINT ck_model_catalog_display_name_not_blank CHECK (char_length(btrim(display_name)) > 0),
    CONSTRAINT ck_model_catalog_status CHECK (status IN ('ACTIVE', 'DISABLED')),
    CONSTRAINT ck_model_catalog_has_purpose CHECK (supports_chat OR supports_embedding),
    CONSTRAINT ck_model_catalog_streaming_needs_chat CHECK (NOT supports_streaming OR supports_chat),
    CONSTRAINT ck_model_catalog_structured_needs_chat CHECK (NOT supports_structured_output OR supports_chat),
    -- 16000 is the largest vector size pgvector can store (EPIC-06 will decide the dimension it indexes).
    CONSTRAINT ck_model_catalog_embedding_dimensions CHECK (
        (supports_embedding AND embedding_dimensions IS NOT NULL AND embedding_dimensions BETWEEN 1 AND 16000)
        OR (NOT supports_embedding AND embedding_dimensions IS NULL)
    ),
    CONSTRAINT ck_model_catalog_context_window CHECK (context_window_tokens IS NULL OR context_window_tokens > 0),
    CONSTRAINT ck_model_catalog_max_output CHECK (max_output_tokens IS NULL OR max_output_tokens > 0),
    CONSTRAINT ck_model_catalog_prices_not_negative CHECK (
        (input_price_per_million IS NULL OR input_price_per_million >= 0)
        AND (output_price_per_million IS NULL OR output_price_per_million >= 0)
    ),
    CONSTRAINT ck_model_catalog_price_metadata CHECK (
        (input_price_per_million IS NULL AND output_price_per_million IS NULL
            AND price_currency IS NULL AND price_as_of IS NULL)
        OR (price_currency ~ '^[A-Z]{3}$' AND price_as_of IS NOT NULL)
    ),
    CONSTRAINT ck_model_catalog_notes_length CHECK (notes IS NULL OR char_length(notes) <= 2000)
);

COMMENT ON TABLE ai_model.model_catalog IS 'Models administrators allow the platform to use (FR-MOD-001). Capability flags are checked before a call (AI_RAG_DESIGN s10).';
COMMENT ON COLUMN ai_model.model_catalog.price_as_of IS 'Date the administrator last checked the provider price list; prices go stale.';

CREATE TRIGGER trg_model_catalog_set_updated_at
    BEFORE UPDATE ON ai_model.model_catalog
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

-- A different embedding size or model identity is a different model: create a new catalogue entry instead (risk 4).
CREATE FUNCTION ai_model.reject_model_identity_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.provider_id IS DISTINCT FROM OLD.provider_id
       OR NEW.model_code IS DISTINCT FROM OLD.model_code
       OR NEW.supports_embedding IS DISTINCT FROM OLD.supports_embedding
       OR NEW.embedding_dimensions IS DISTINCT FROM OLD.embedding_dimensions THEN
        RAISE EXCEPTION 'The provider, model code and embedding size of a catalogue entry are immutable (model %)', OLD.model_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_model_catalog_identity_immutable
    BEFORE UPDATE ON ai_model.model_catalog
    FOR EACH ROW EXECUTE FUNCTION ai_model.reject_model_identity_change();

CREATE TABLE ai_model.provider_secret_refs (
    secret_ref_id        UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    provider_id          UUID         NOT NULL REFERENCES ai_model.model_providers (provider_id) ON DELETE RESTRICT,
    -- Reserved for per-tenant keys. Must be NULL for now (B-04).
    tenant_id            UUID         REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    -- A NAME that points at a secret, never the secret itself:
    --   projects/<project id or number>/secrets/<name>[/versions/<number|latest>]   (Google Secret Manager)
    --   env:<UPPER_CASE_NAME>                                                      (local development only; the service
    --                                                                               refuses it outside the local profile)
    secret_resource_name VARCHAR(500) NOT NULL,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by           UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    updated_by           UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    version              BIGINT       NOT NULL DEFAULT 0,

    CONSTRAINT ck_provider_secret_refs_platform_wide_only CHECK (tenant_id IS NULL),
    CONSTRAINT ck_provider_secret_refs_reference_format CHECK (
        secret_resource_name ~ '^projects/([a-z][a-z0-9-]{4,28}[a-z0-9]|[0-9]{1,20})/secrets/[A-Za-z0-9_-]{1,255}(/versions/([0-9]+|latest))?$'
        OR secret_resource_name ~ '^env:[A-Z][A-Z0-9_]{0,99}$'
    )
);

CREATE UNIQUE INDEX uq_provider_secret_refs_platform ON ai_model.provider_secret_refs (provider_id) WHERE tenant_id IS NULL;

COMMENT ON TABLE ai_model.provider_secret_refs IS 'Where to find a provider credential at runtime (FR-MOD-004). Holds names only; values live in the secrets manager.';

CREATE TRIGGER trg_provider_secret_refs_set_updated_at
    BEFORE UPDATE ON ai_model.provider_secret_refs
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

CREATE TABLE ai_model.tenant_model_configs (
    config_id   UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id   UUID         NOT NULL REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    model_id    UUID         NOT NULL REFERENCES ai_model.model_catalog (model_id) ON DELETE RESTRICT,
    purpose     VARCHAR(20)  NOT NULL,
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    -- Non-secret tuning only (the service validates the allowed keys). Never credentials.
    config_json JSONB        NOT NULL DEFAULT '{}'::jsonb,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by  UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    updated_by  UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    version     BIGINT       NOT NULL DEFAULT 0,

    CONSTRAINT uq_tenant_model_configs UNIQUE (tenant_id, model_id, purpose),
    CONSTRAINT ck_tenant_model_configs_purpose CHECK (purpose IN ('CHAT', 'EMBEDDING')),
    CONSTRAINT ck_tenant_model_configs_json_object CHECK (jsonb_typeof(config_json) = 'object'),
    CONSTRAINT ck_tenant_model_configs_json_size CHECK (octet_length(config_json::text) <= 8192)
);

CREATE INDEX idx_tenant_model_configs_model ON ai_model.tenant_model_configs (model_id);

COMMENT ON TABLE ai_model.tenant_model_configs IS 'Explicit allow-list: a tenant may use a model for a purpose only when an enabled row exists (FR-MOD-003, B-05).';

CREATE TRIGGER trg_tenant_model_configs_set_updated_at
    BEFORE UPDATE ON ai_model.tenant_model_configs
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

-- A model can only be enabled for a purpose it supports.
CREATE FUNCTION ai_model.enforce_model_supports_purpose() RETURNS trigger
    LANGUAGE plpgsql AS $$
DECLARE
    supported BOOLEAN;
BEGIN
    SELECT CASE NEW.purpose WHEN 'CHAT' THEN supports_chat WHEN 'EMBEDDING' THEN supports_embedding ELSE FALSE END
      INTO supported FROM ai_model.model_catalog WHERE model_id = NEW.model_id;
    IF supported IS NOT TRUE THEN
        RAISE EXCEPTION 'Model % does not support the purpose %', NEW.model_id, NEW.purpose
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_tenant_model_configs_purpose
    BEFORE INSERT OR UPDATE OF model_id, purpose ON ai_model.tenant_model_configs
    FOR EACH ROW EXECUTE FUNCTION ai_model.enforce_model_supports_purpose();
