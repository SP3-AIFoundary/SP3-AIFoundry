-- EPIC-02 / V10: least-privilege grants for the runtime role and row-level security (decision A-17, D-08 revisited).
-- The runtime role (Flyway placeholder app_role) must already exist, is not a superuser, owns nothing and has no
-- BYPASSRLS, so the policies below apply to it. RLS is defence in depth only: the service layer still authorises
-- every request (SECURITY_AND_GOVERNANCE.md).

GRANT USAGE ON SCHEMA identity TO ${app_role};

-- Users are never deleted. System roles and the permission catalogue are changed only by migrations.
GRANT SELECT, INSERT, UPDATE ON identity.users TO ${app_role};
GRANT SELECT ON identity.permissions, identity.roles, identity.role_permissions TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON identity.tenant_users TO ${app_role};
GRANT SELECT, INSERT, DELETE ON identity.user_roles, identity.platform_user_roles TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON identity.invitations TO ${app_role};
-- Expired tokens are purged by a maintenance task, so DELETE is granted on this table only.
GRANT SELECT, INSERT, UPDATE, DELETE ON identity.refresh_tokens TO ${app_role};

-- Tenant context is set per transaction by the application (set_config(..., true)); when nothing is set no row is visible.
--   sp3.tenant_id      the tenant the verified principal is acting in
--   sp3.user_id        the verified principal (lets a user read their own memberships, needed before a tenant is chosen)
--   sp3.platform_scope 'on' only for a verified platform operator
ALTER TABLE identity.tenant_users ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.user_roles   ENABLE ROW LEVEL SECURITY;

CREATE POLICY tenant_users_select ON identity.tenant_users FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR user_id   = nullif(current_setting('sp3.user_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY tenant_users_insert ON identity.tenant_users FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY tenant_users_update ON identity.tenant_users FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on')
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on');

CREATE POLICY user_roles_select ON identity.user_roles FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR user_id   = nullif(current_setting('sp3.user_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY user_roles_insert ON identity.user_roles FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY user_roles_delete ON identity.user_roles FOR DELETE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on');
