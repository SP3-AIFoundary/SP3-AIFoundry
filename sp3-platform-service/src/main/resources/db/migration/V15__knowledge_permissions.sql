-- EPIC-04 / V15: permissions of knowledge-base management and their grants (decision C-03).
--   TENANT_KB_READ    owner, admin, member, reviewer: see the names and descriptions of the tenant's knowledge bases.
--                     Document-level access is a separate matter (EPIC-07).
--   TENANT_KB_MANAGE  owner, admin: create, edit, archive and restore.
-- Platform administrators receive nothing: they cannot see a tenant's knowledge bases (C-03).

INSERT INTO identity.permissions (code, scope, description) VALUES
    ('TENANT_KB_READ',   'TENANT', 'View the knowledge bases of the own tenant'),
    ('TENANT_KB_MANAGE', 'TENANT', 'Create, edit, archive and restore the knowledge bases of the own tenant');

INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'TENANT'
FROM identity.roles r JOIN identity.permissions p ON p.code = 'TENANT_KB_READ'
WHERE r.code IN ('TENANT_OWNER', 'TENANT_ADMIN', 'TENANT_MEMBER', 'TENANT_REVIEWER');

INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'TENANT'
FROM identity.roles r JOIN identity.permissions p ON p.code = 'TENANT_KB_MANAGE'
WHERE r.code IN ('TENANT_OWNER', 'TENANT_ADMIN');
