-- EPIC-02 / V6: identity schema - users, permissions, roles, memberships and role assignments.
-- Based on DATABASE.md (users, tenant_users, roles, permissions, user_roles, role_permissions), extended by the
-- approved decisions A-01..A-18 (see sp3-documentation/EPIC-02-analysis-and-plan.md).
--   A-04: one users table; user_type PLATFORM (SP3 operators) or TENANT (customer users). Platform operators are not
--         tenant members and hold platform-scoped roles through identity.platform_user_roles.
--   A-05: only the five approved system roles exist; custom tenant roles are a later extension (roles.tenant_id is
--         already nullable-ready for that, but no custom role can be created yet by the application).
--   A-06: a TENANT user may belong to several tenants (tenant_users has a composite key).

CREATE SCHEMA IF NOT EXISTS identity;

CREATE TABLE identity.users (
    user_id              UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    email                VARCHAR(320)  NOT NULL,
    display_name         VARCHAR(200)  NOT NULL,
    user_type            VARCHAR(20)   NOT NULL,
    status               VARCHAR(30)   NOT NULL DEFAULT 'INVITED',
    -- NULL until the invitation is accepted. Never returned by any API, never logged.
    password_hash        VARCHAR(255),
    must_change_password BOOLEAN       NOT NULL DEFAULT FALSE,
    password_changed_at  TIMESTAMPTZ,
    failed_login_count   INTEGER       NOT NULL DEFAULT 0,
    locked_until         TIMESTAMPTZ,
    last_login_at        TIMESTAMPTZ,
    created_at           TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ   NOT NULL DEFAULT now(),
    -- NULL = created by the system (bootstrap) rather than by another user.
    created_by           UUID          REFERENCES identity.users (user_id),
    updated_by           UUID          REFERENCES identity.users (user_id),
    version              BIGINT        NOT NULL DEFAULT 0,

    CONSTRAINT uq_users_email UNIQUE (email),
    CONSTRAINT ck_users_email_normalised CHECK (
        email = lower(btrim(email)) AND email ~ '^[^@\s]+@[^@\s]+$'
    ),
    CONSTRAINT ck_users_display_name_not_blank CHECK (char_length(btrim(display_name)) > 0),
    CONSTRAINT ck_users_user_type CHECK (user_type IN ('PLATFORM', 'TENANT')),
    CONSTRAINT ck_users_status CHECK (status IN ('INVITED', 'ACTIVE', 'DEACTIVATED')),
    -- An ACTIVE account must have credentials; an INVITED account must not have any yet.
    CONSTRAINT ck_users_active_has_password CHECK (status <> 'ACTIVE' OR password_hash IS NOT NULL),
    CONSTRAINT ck_users_invited_no_password CHECK (status <> 'INVITED' OR password_hash IS NULL),
    CONSTRAINT ck_users_failed_login_count CHECK (failed_login_count >= 0)
);

COMMENT ON TABLE identity.users IS 'Platform operators and customer users (FR-IAM-001/003). Rows are never deleted: DEACTIVATED is the end state.';
COMMENT ON COLUMN identity.users.password_hash IS 'Salted adaptive hash only. Never exposed through an API or log.';

CREATE TRIGGER trg_users_set_updated_at
    BEFORE UPDATE ON identity.users
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

CREATE TABLE identity.permissions (
    permission_id UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    code          VARCHAR(100) NOT NULL,
    scope         VARCHAR(20)  NOT NULL,
    description   TEXT         NOT NULL,

    CONSTRAINT uq_permissions_code UNIQUE (code),
    CONSTRAINT uq_permissions_id_scope UNIQUE (permission_id, scope),
    CONSTRAINT ck_permissions_scope CHECK (scope IN ('PLATFORM', 'TENANT')),
    CONSTRAINT ck_permissions_code_format CHECK (code ~ '^[A-Z][A-Z0-9_]*$')
);

COMMENT ON TABLE identity.permissions IS 'Permission catalogue. Owned by code and migrations: each epic adds the permissions of its own features.';

CREATE TABLE identity.roles (
    role_id     UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    -- NULL for system roles. Reserved for future tenant-defined roles (not enabled by decision A-05).
    tenant_id   UUID         REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    scope       VARCHAR(20)  NOT NULL,
    code        VARCHAR(50)  NOT NULL,
    name        VARCHAR(100) NOT NULL,
    description TEXT         NOT NULL,
    is_system   BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT uq_roles_id_scope UNIQUE (role_id, scope),
    CONSTRAINT ck_roles_scope CHECK (scope IN ('PLATFORM', 'TENANT')),
    CONSTRAINT ck_roles_code_format CHECK (code ~ '^[A-Z][A-Z0-9_]*$'),
    CONSTRAINT ck_roles_platform_has_no_tenant CHECK (scope <> 'PLATFORM' OR tenant_id IS NULL),
    CONSTRAINT ck_roles_system_has_no_tenant CHECK (NOT is_system OR tenant_id IS NULL)
);

CREATE UNIQUE INDEX uq_roles_system_code ON identity.roles (code) WHERE tenant_id IS NULL;
CREATE UNIQUE INDEX uq_roles_tenant_code ON identity.roles (tenant_id, code) WHERE tenant_id IS NOT NULL;

-- scope is repeated here so that the composite foreign keys below prove that a platform permission can never be
-- attached to a tenant role (and vice versa).
CREATE TABLE identity.role_permissions (
    role_id       UUID        NOT NULL,
    permission_id UUID        NOT NULL,
    scope         VARCHAR(20) NOT NULL,

    PRIMARY KEY (role_id, permission_id),
    FOREIGN KEY (role_id, scope)       REFERENCES identity.roles (role_id, scope)             ON DELETE CASCADE,
    FOREIGN KEY (permission_id, scope) REFERENCES identity.permissions (permission_id, scope) ON DELETE CASCADE
);

CREATE INDEX idx_role_permissions_permission ON identity.role_permissions (permission_id);

CREATE TABLE identity.tenant_users (
    tenant_id  UUID         NOT NULL REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    user_id    UUID         NOT NULL REFERENCES identity.users (user_id)     ON DELETE RESTRICT,
    status     VARCHAR(30)  NOT NULL DEFAULT 'INVITED',
    joined_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT now(),

    PRIMARY KEY (tenant_id, user_id),
    CONSTRAINT ck_tenant_users_status CHECK (status IN ('INVITED', 'ACTIVE', 'DEACTIVATED'))
);

CREATE INDEX idx_tenant_users_user ON identity.tenant_users (user_id);

CREATE TRIGGER trg_tenant_users_set_updated_at
    BEFORE UPDATE ON identity.tenant_users
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

-- Only TENANT-type users can be tenant members; PLATFORM operators cannot be attached to a customer tenant.
CREATE FUNCTION identity.enforce_tenant_member_type() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF (SELECT user_type FROM identity.users WHERE user_id = NEW.user_id) <> 'TENANT' THEN
        RAISE EXCEPTION 'Only TENANT users can be members of a tenant (user %)', NEW.user_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_tenant_users_member_type
    BEFORE INSERT ON identity.tenant_users
    FOR EACH ROW EXECUTE FUNCTION identity.enforce_tenant_member_type();

-- Tenant-scoped role assignment. The composite FK guarantees the user is a member of THAT tenant.
CREATE TABLE identity.user_roles (
    tenant_id   UUID        NOT NULL,
    user_id     UUID        NOT NULL,
    role_id     UUID        NOT NULL,
    role_scope  VARCHAR(20) NOT NULL DEFAULT 'TENANT',
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    assigned_by UUID        REFERENCES identity.users (user_id),

    PRIMARY KEY (tenant_id, user_id, role_id),
    CONSTRAINT ck_user_roles_tenant_scope CHECK (role_scope = 'TENANT'),
    FOREIGN KEY (tenant_id, user_id) REFERENCES identity.tenant_users (tenant_id, user_id) ON DELETE CASCADE,
    FOREIGN KEY (role_id, role_scope) REFERENCES identity.roles (role_id, scope) ON DELETE RESTRICT
);

CREATE INDEX idx_user_roles_role ON identity.user_roles (role_id);

-- Platform-wide role assignment for SP3 operators (not part of the starter design; needed by decision A-04).
CREATE TABLE identity.platform_user_roles (
    user_id     UUID        NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    role_id     UUID        NOT NULL,
    role_scope  VARCHAR(20) NOT NULL DEFAULT 'PLATFORM',
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    assigned_by UUID        REFERENCES identity.users (user_id),

    PRIMARY KEY (user_id, role_id),
    CONSTRAINT ck_platform_user_roles_scope CHECK (role_scope = 'PLATFORM'),
    FOREIGN KEY (role_id, role_scope) REFERENCES identity.roles (role_id, scope) ON DELETE RESTRICT
);

CREATE FUNCTION identity.enforce_platform_operator_type() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF (SELECT user_type FROM identity.users WHERE user_id = NEW.user_id) <> 'PLATFORM' THEN
        RAISE EXCEPTION 'Only PLATFORM users can hold platform roles (user %)', NEW.user_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_platform_user_roles_user_type
    BEFORE INSERT ON identity.platform_user_roles
    FOR EACH ROW EXECUTE FUNCTION identity.enforce_platform_operator_type();

-- A user's type is fixed once created (otherwise the two guards above could be bypassed afterwards).
CREATE FUNCTION identity.reject_user_type_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.user_type <> OLD.user_type THEN
        RAISE EXCEPTION 'identity.users.user_type is immutable' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_users_user_type_immutable
    BEFORE UPDATE ON identity.users
    FOR EACH ROW EXECUTE FUNCTION identity.reject_user_type_change();
