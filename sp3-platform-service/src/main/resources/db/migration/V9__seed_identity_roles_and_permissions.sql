-- EPIC-02 / V9: the permission catalogue and the five approved system roles (decision A-05).
-- Only permissions for features that exist today are created. Reports, settings, payments, document work and
-- review do not exist yet: each later epic adds its own permissions in its own migration and grants them to the roles
-- below. Convention: TENANT_OWNER receives every TENANT-scope permission, TENANT_ADMIN the management ones,
-- PLATFORM_ADMIN every PLATFORM-scope permission. TENANT_MEMBER and TENANT_REVIEWER currently hold none
-- (they can sign in and see their own profile); their permissions arrive with the features they use.

INSERT INTO identity.permissions (code, scope, description) VALUES
    ('PLATFORM_TENANT_READ',      'PLATFORM', 'View tenants (list and detail)'),
    ('PLATFORM_TENANT_MANAGE',    'PLATFORM', 'Create tenants, edit tenant details, change lifecycle status, invite the initial tenant owner'),
    ('PLATFORM_TENANT_USER_READ', 'PLATFORM', 'View the users and role assignments of any tenant'),
    ('PLATFORM_USER_READ',        'PLATFORM', 'View SP3 platform operators'),
    ('PLATFORM_USER_MANAGE',      'PLATFORM', 'Invite, edit and deactivate SP3 platform operators and assign platform roles'),
    ('TENANT_USER_READ',          'TENANT',   'View the users and role assignments of the own tenant'),
    ('TENANT_USER_MANAGE',        'TENANT',   'Invite, edit, deactivate and assign roles to users of the own tenant'),
    ('TENANT_ROLE_READ',          'TENANT',   'View the role catalogue');

INSERT INTO identity.roles (scope, code, name, description) VALUES
    ('PLATFORM', 'PLATFORM_ADMIN',  'Platform administrator', 'System-wide access for SP3 operators: tenants, platform users and, as they are built, platform reports, settings and billing'),
    ('TENANT',   'TENANT_OWNER',    'Tenant owner',           'Full access to all activity of the own tenant'),
    ('TENANT',   'TENANT_ADMIN',    'Tenant administrator',   'Manages users, tenant settings and reports of the own tenant'),
    ('TENANT',   'TENANT_MEMBER',   'Tenant member',          'Uses the tenant''s facilities, for example to generate reports'),
    ('TENANT',   'TENANT_REVIEWER', 'Tenant reviewer',        'Reviews work done by members where needed');

-- PLATFORM_ADMIN: every platform permission.
INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'PLATFORM'
FROM identity.roles r CROSS JOIN identity.permissions p
WHERE r.code = 'PLATFORM_ADMIN' AND p.scope = 'PLATFORM';

-- TENANT_OWNER: every tenant permission.
INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'TENANT'
FROM identity.roles r CROSS JOIN identity.permissions p
WHERE r.code = 'TENANT_OWNER' AND p.scope = 'TENANT';

-- TENANT_ADMIN: user management and the role catalogue (FR-IAM-003: customer administrators manage users).
INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'TENANT'
FROM identity.roles r JOIN identity.permissions p
  ON p.code IN ('TENANT_USER_READ', 'TENANT_USER_MANAGE', 'TENANT_ROLE_READ')
WHERE r.code = 'TENANT_ADMIN';
