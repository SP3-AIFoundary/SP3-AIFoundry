-- EPIC-08 / V25: permissions, least-privilege grants and row-level security for assistants (decision H-01).
--   TENANT_ASSISTANT_MANAGE  owner, admin: create, edit, publish, archive, restore, set who may use, use the playground.
--   TENANT_ASSISTANT_USE     owner, admin, member, reviewer: use published assistants they are allowed on (chat: EPIC-09).
-- Platform administrators receive nothing: they cannot see a tenant's assistants (tenant-only row-level security as in V19, V23).
-- assistants have no DELETE right (archive only); versions can only delete a draft (trigger); access rows are replaced as a whole.

INSERT INTO identity.permissions (code, scope, description) VALUES
    ('TENANT_ASSISTANT_MANAGE', 'TENANT', 'Create, edit, publish, archive and restore the assistants of the own tenant and choose who may use them'),
    ('TENANT_ASSISTANT_USE',    'TENANT', 'Use the published assistants of the own tenant that the user is allowed on');

INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'TENANT'
FROM identity.roles r JOIN identity.permissions p ON p.code = 'TENANT_ASSISTANT_USE'
WHERE r.code IN ('TENANT_OWNER', 'TENANT_ADMIN', 'TENANT_MEMBER', 'TENANT_REVIEWER');

INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'TENANT'
FROM identity.roles r JOIN identity.permissions p ON p.code = 'TENANT_ASSISTANT_MANAGE'
WHERE r.code IN ('TENANT_OWNER', 'TENANT_ADMIN');

GRANT USAGE ON SCHEMA assistant TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON assistant.assistants TO ${app_role};
GRANT SELECT, INSERT, UPDATE, DELETE ON assistant.assistant_versions TO ${app_role};
GRANT SELECT, INSERT, DELETE ON assistant.assistant_version_knowledge_bases TO ${app_role};
GRANT SELECT, INSERT, DELETE ON assistant.assistant_access TO ${app_role};

ALTER TABLE assistant.assistants ENABLE ROW LEVEL SECURITY;
ALTER TABLE assistant.assistant_versions ENABLE ROW LEVEL SECURITY;
ALTER TABLE assistant.assistant_version_knowledge_bases ENABLE ROW LEVEL SECURITY;
ALTER TABLE assistant.assistant_access ENABLE ROW LEVEL SECURITY;

CREATE POLICY assistants_select ON assistant.assistants FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY assistants_insert ON assistant.assistants FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY assistants_update ON assistant.assistants FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);

CREATE POLICY assistant_versions_select ON assistant.assistant_versions FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY assistant_versions_insert ON assistant.assistant_versions FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY assistant_versions_update ON assistant.assistant_versions FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY assistant_versions_delete ON assistant.assistant_versions FOR DELETE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);

CREATE POLICY assistant_version_kbs_select ON assistant.assistant_version_knowledge_bases FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY assistant_version_kbs_insert ON assistant.assistant_version_knowledge_bases FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY assistant_version_kbs_delete ON assistant.assistant_version_knowledge_bases FOR DELETE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);

CREATE POLICY assistant_access_select ON assistant.assistant_access FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY assistant_access_insert ON assistant.assistant_access FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY assistant_access_delete ON assistant.assistant_access FOR DELETE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);

REVOKE ALL ON FUNCTION assistant.usable_assistants(UUID, UUID) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION assistant.usable_assistants(UUID, UUID) TO ${app_role};
REVOKE ALL ON FUNCTION assistant.can_use_assistant(UUID, UUID, UUID) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION assistant.can_use_assistant(UUID, UUID, UUID) TO ${app_role};
REVOKE ALL ON FUNCTION assistant.protect_published_version() FROM PUBLIC;
REVOKE ALL ON FUNCTION assistant.require_published_current() FROM PUBLIC;
REVOKE ALL ON FUNCTION assistant.guard_version_knowledge_bases() FROM PUBLIC;
REVOKE ALL ON FUNCTION assistant.require_restricted_assistant() FROM PUBLIC;
