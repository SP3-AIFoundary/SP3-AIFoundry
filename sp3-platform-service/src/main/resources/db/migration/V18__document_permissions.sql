-- EPIC-05 / V18: permissions of document management and their grants (decision E-08).
--   TENANT_DOC_READ    owner, admin, member, reviewer: see documents, their status and processing history.
--   TENANT_DOC_MANAGE  owner, admin: upload, add versions, retry processing, archive and restore.
-- Platform administrators receive nothing: they cannot see a tenant's documents.

INSERT INTO identity.permissions (code, scope, description) VALUES
    ('TENANT_DOC_READ',   'TENANT', 'View the documents of the own tenant and their processing status'),
    ('TENANT_DOC_MANAGE', 'TENANT', 'Upload documents and new versions, retry processing, archive and restore documents of the own tenant');

INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'TENANT'
FROM identity.roles r JOIN identity.permissions p ON p.code = 'TENANT_DOC_READ'
WHERE r.code IN ('TENANT_OWNER', 'TENANT_ADMIN', 'TENANT_MEMBER', 'TENANT_REVIEWER');

INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'TENANT'
FROM identity.roles r JOIN identity.permissions p ON p.code = 'TENANT_DOC_MANAGE'
WHERE r.code IN ('TENANT_OWNER', 'TENANT_ADMIN');
