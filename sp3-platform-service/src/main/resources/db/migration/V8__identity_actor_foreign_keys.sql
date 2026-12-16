-- EPIC-02 / V8: foreign keys that EPIC-01 left open because identity.users did not exist yet.
--   platform.tenants.created_by / updated_by and governance.audit_logs.actor_user_id -> identity.users.
-- Rows written by EPIC-01 before authentication existed can only be development or test data (every API call
-- was rejected with 401). If such rows exist they reference users that do not exist, so the migration stops with an
-- explicit message instead of failing on an opaque constraint error. Resolve by removing that data or inserting the
-- matching users, then run the migration again. Nothing is deleted automatically.

DO $$
DECLARE
    orphan_tenants BIGINT;
    orphan_audit   BIGINT;
BEGIN
    SELECT count(*) INTO orphan_tenants FROM platform.tenants;
    SELECT count(*) INTO orphan_audit FROM governance.audit_logs WHERE actor_user_id IS NOT NULL;
    IF orphan_tenants > 0 OR orphan_audit > 0 THEN
        RAISE EXCEPTION
            'V8 cannot add actor foreign keys: % tenant row(s) and % audit row(s) reference user ids that do not exist in identity.users. Remove this pre-authentication development data or create the matching users, then re-run.',
            orphan_tenants, orphan_audit;
    END IF;
END;
$$;

ALTER TABLE platform.tenants
    ADD CONSTRAINT fk_tenants_created_by FOREIGN KEY (created_by) REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    ADD CONSTRAINT fk_tenants_updated_by FOREIGN KEY (updated_by) REFERENCES identity.users (user_id) ON DELETE RESTRICT;

ALTER TABLE governance.audit_logs
    ADD CONSTRAINT fk_audit_logs_actor FOREIGN KEY (actor_user_id) REFERENCES identity.users (user_id) ON DELETE RESTRICT;

COMMENT ON COLUMN platform.tenants.created_by IS 'Platform administrator user id (FK to identity.users).';
