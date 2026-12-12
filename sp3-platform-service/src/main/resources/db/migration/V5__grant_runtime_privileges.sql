-- EPIC-01 / V5: least-privilege grants for the runtime role.
-- The runtime role name is a Flyway placeholder (spring.flyway.placeholders.app_role / flyway placeholders),
-- default 'sp3_app' locally, so no environment-specific name is hardcoded in the migration.
-- The runtime role must already exist (created outside migrations: local init script, or Cloud SQL provisioning).
-- Runtime role: no superuser, no BYPASSRLS, not an owner of any table.

GRANT USAGE ON SCHEMA platform   TO ${app_role};
GRANT USAGE ON SCHEMA governance TO ${app_role};

-- Tenants are never physically deleted (Closed is a lifecycle state), so no DELETE.
GRANT SELECT, INSERT, UPDATE ON platform.tenants TO ${app_role};
GRANT SELECT, INSERT, UPDATE, DELETE ON platform.tenant_settings TO ${app_role};

-- Audit is append-only: insert and read only.
GRANT SELECT, INSERT ON governance.audit_logs TO ${app_role};
