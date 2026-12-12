-- EPIC-01 / V2: platform.tenants
-- Based on DATABASE_DDL_STARTER.md, extended with the approved decisions:
--   D-04 metadata: description (optional), owner_contact_email (required)
--   D-10 slug rules: lowercase a-z0-9 and hyphens, 3-63 chars (reserved words are enforced in the service layer)
--   actor columns (created_by/updated_by) have NO foreign key yet: identity.users is created by EPIC-02,
--   which must add the FK in its own migration.
--   version: optimistic locking.

CREATE TABLE platform.tenants (
    tenant_id           UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    name                VARCHAR(200)  NOT NULL,
    slug                VARCHAR(63)   NOT NULL,
    status              VARCHAR(30)   NOT NULL DEFAULT 'PENDING',
    description         TEXT,
    owner_contact_email VARCHAR(320)  NOT NULL,
    created_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by          UUID          NOT NULL,
    updated_by          UUID          NOT NULL,
    version             BIGINT        NOT NULL DEFAULT 0,

    CONSTRAINT uq_tenants_slug UNIQUE (slug),
    CONSTRAINT ck_tenants_status CHECK (status IN ('PENDING', 'ACTIVE', 'SUSPENDED', 'CLOSED')),
    CONSTRAINT ck_tenants_slug_format CHECK (
        slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$' AND char_length(slug) BETWEEN 3 AND 63
    ),
    CONSTRAINT ck_tenants_name_not_blank CHECK (char_length(btrim(name)) > 0),
    CONSTRAINT ck_tenants_owner_email_normalised CHECK (
        owner_contact_email = lower(btrim(owner_contact_email))
        AND owner_contact_email ~ '^[^@\s]+@[^@\s]+$'
    )
);

COMMENT ON TABLE platform.tenants IS 'Customer workspaces (BR-001). One row per tenant.';
COMMENT ON COLUMN platform.tenants.created_by IS 'Platform administrator user id. FK to identity.users is added by EPIC-02.';

-- Listing / filtering
CREATE INDEX idx_tenants_status_created_at ON platform.tenants (status, created_at DESC);
CREATE INDEX idx_tenants_created_at ON platform.tenants (created_at DESC);
-- Search (ILIKE '%term%') on name and slug
CREATE INDEX idx_tenants_name_trgm ON platform.tenants USING gin (lower(name) gin_trgm_ops);
CREATE INDEX idx_tenants_slug_trgm ON platform.tenants USING gin (slug gin_trgm_ops);

-- Keep updated_at honest regardless of the caller.
CREATE FUNCTION platform.set_updated_at() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_tenants_set_updated_at
    BEFORE UPDATE ON platform.tenants
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

-- Defence in depth for the approved lifecycle matrix (D-03). The service layer is the primary
-- guard and returns a friendly error; this trigger guarantees that no code path (including
-- manual SQL by the runtime role) can reactivate a CLOSED tenant or make any other invalid jump.
-- If the matrix changes, BOTH TenantStatusPolicy (service) and this function must change,
-- through a new migration.
--   PENDING   -> ACTIVE, CLOSED
--   ACTIVE    -> SUSPENDED, CLOSED
--   SUSPENDED -> ACTIVE, CLOSED
--   CLOSED    -> (terminal)
CREATE FUNCTION platform.enforce_tenant_status_transition() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status = OLD.status THEN
        RETURN NEW;
    END IF;

    IF (OLD.status, NEW.status) IN (
        ('PENDING',   'ACTIVE'),
        ('PENDING',   'CLOSED'),
        ('ACTIVE',    'SUSPENDED'),
        ('ACTIVE',    'CLOSED'),
        ('SUSPENDED', 'ACTIVE'),
        ('SUSPENDED', 'CLOSED')
    ) THEN
        RETURN NEW;
    END IF;

    RAISE EXCEPTION 'Invalid tenant status transition % -> %', OLD.status, NEW.status
        USING ERRCODE = 'check_violation', CONSTRAINT = 'tenant_status_transition';
END;
$$;

CREATE TRIGGER trg_tenants_enforce_status_transition
    BEFORE UPDATE OF status ON platform.tenants
    FOR EACH ROW EXECUTE FUNCTION platform.enforce_tenant_status_transition();
