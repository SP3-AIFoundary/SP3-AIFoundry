-- EPIC-09 / V27: least-privilege grants and row-level security for conversations (decision I-02).
-- Every policy needs BOTH the tenant and the owning user from the verified token (sp3.tenant_id and sp3.user_id): a row is
-- visible only to the user who owns the conversation. Tenant owners and administrators, other users and platform
-- administrators see nothing. No new permission: using an assistant is TENANT_ASSISTANT_USE (V25), checked by the application.
-- Questions and finished answers cannot be updated (trigger in V26). Rows below a conversation are removed only when the
-- conversation is deleted (cascade), so the application role has no DELETE right on messages, sources or feedback tables except
-- feedback (a person may take their rating back).

GRANT USAGE ON SCHEMA conversation TO ${app_role};
GRANT SELECT, INSERT, UPDATE, DELETE ON conversation.conversations TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON conversation.messages TO ${app_role};
GRANT SELECT, INSERT ON conversation.message_sources TO ${app_role};
GRANT SELECT, INSERT, UPDATE, DELETE ON conversation.message_feedback TO ${app_role};

ALTER TABLE conversation.conversations ENABLE ROW LEVEL SECURITY;
ALTER TABLE conversation.messages ENABLE ROW LEVEL SECURITY;
ALTER TABLE conversation.message_sources ENABLE ROW LEVEL SECURITY;
ALTER TABLE conversation.message_feedback ENABLE ROW LEVEL SECURITY;

CREATE POLICY conversations_select ON conversation.conversations FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
       AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid);
CREATE POLICY conversations_insert ON conversation.conversations FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
            AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid);
CREATE POLICY conversations_update ON conversation.conversations FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
       AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
            AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid);
CREATE POLICY conversations_delete ON conversation.conversations FOR DELETE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
       AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid);

CREATE POLICY messages_select ON conversation.messages FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
       AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid);
CREATE POLICY messages_insert ON conversation.messages FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
            AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid);
CREATE POLICY messages_update ON conversation.messages FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
       AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
            AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid);

CREATE POLICY message_sources_select ON conversation.message_sources FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
       AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid);
CREATE POLICY message_sources_insert ON conversation.message_sources FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
            AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid);

CREATE POLICY message_feedback_select ON conversation.message_feedback FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
       AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid);
CREATE POLICY message_feedback_insert ON conversation.message_feedback FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
            AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid);
CREATE POLICY message_feedback_update ON conversation.message_feedback FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
       AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
            AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid);
CREATE POLICY message_feedback_delete ON conversation.message_feedback FOR DELETE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
       AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid);

REVOKE ALL ON FUNCTION conversation.guard_messages() FROM PUBLIC;
REVOKE ALL ON FUNCTION conversation.guard_message_sources() FROM PUBLIC;
REVOKE ALL ON FUNCTION conversation.guard_message_feedback() FROM PUBLIC;
