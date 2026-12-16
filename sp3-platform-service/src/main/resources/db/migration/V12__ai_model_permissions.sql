-- EPIC-03 / V12: permissions of the model management features and their grants to the system roles (proposal B-06).
-- Same convention as V9: PLATFORM_ADMIN receives every platform permission, TENANT_OWNER every tenant permission,
-- TENANT_ADMIN the tenant permissions listed here. TENANT_MEMBER and TENANT_REVIEWER receive none yet.

INSERT INTO identity.permissions (code, scope, description) VALUES
    ('PLATFORM_MODEL_READ',          'PLATFORM', 'View AI providers, the model catalogue and secret references (never secret values)'),
    ('PLATFORM_MODEL_MANAGE',        'PLATFORM', 'Configure and approve AI providers, manage the model catalogue and secret references, test a provider connection'),
    ('PLATFORM_TENANT_MODEL_MANAGE', 'PLATFORM', 'View and change which AI models each tenant may use'),
    ('TENANT_MODEL_READ',            'TENANT',   'View the AI models enabled for the own tenant');

INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'PLATFORM'
FROM identity.roles r JOIN identity.permissions p
  ON p.code IN ('PLATFORM_MODEL_READ', 'PLATFORM_MODEL_MANAGE', 'PLATFORM_TENANT_MODEL_MANAGE')
WHERE r.code = 'PLATFORM_ADMIN';

INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'TENANT'
FROM identity.roles r JOIN identity.permissions p ON p.code = 'TENANT_MODEL_READ'
WHERE r.code IN ('TENANT_OWNER', 'TENANT_ADMIN');
