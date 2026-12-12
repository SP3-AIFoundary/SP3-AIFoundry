-- EPIC-01 / V3: platform.tenant_settings (decision D-05: table only, no API yet).
-- Setting keys are not defined by the documentation, so no write API is exposed in EPIC-01.
-- Do not store secrets here (BR-009): provider credentials belong in Secret Manager, referenced elsewhere.

CREATE TABLE platform.tenant_settings (
    setting_id    UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id     UUID          NOT NULL REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    setting_key   VARCHAR(100)  NOT NULL,
    setting_value TEXT          NOT NULL,
    updated_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_by    UUID,

    CONSTRAINT uq_tenant_settings_tenant_key UNIQUE (tenant_id, setting_key),
    CONSTRAINT ck_tenant_settings_key_format CHECK (setting_key ~ '^[a-z0-9]+([._-][a-z0-9]+)*$')
);

CREATE TRIGGER trg_tenant_settings_set_updated_at
    BEFORE UPDATE ON platform.tenant_settings
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();
