-- EPIC-09 / V26: conversations, messages, the sources of an answer, and feedback.
--
-- Decisions I-01..I-16 (approved as defaults). Meaning, in plain words:
--   * A conversation belongs to one user and one assistant. Only that user can ever read it: every table carries the owning
--     user_id and a composite foreign key keeps it identical down the chain (I-02). Policies are in V27.
--   * A question is a USER message. Its answer is one ASSISTANT message that points at it (in_reply_to). The answer row is created
--     as PENDING before the model is called, so at most one question is in flight per conversation (I-09), and becomes COMPLETED
--     or FAILED. A FAILED answer can be retried: the same row is updated, the question is never lost or duplicated (I-10).
--   * Sources are references only (chunk, document, version, page, section, score). The passage text is never copied, and the
--     document name is read again when the history is shown, only while the person may still read the document (I-08).
--   * Feedback is one UP or DOWN per answer, with an optional comment, changeable (I-11).
--   * A user deletes a conversation for good: DELETE on conversations cascades to everything under it (I-07). There is no
--     retention purge in this epic; the audit log keeps ids only (I-16).
-- Nothing in these tables is ever written to logs or audit details.

CREATE SCHEMA IF NOT EXISTS conversation;

-- ---------------------------------------------------------------------------------------------------------------------
-- conversations
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE conversation.conversations (
    conversation_id UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       UUID         NOT NULL REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    user_id         UUID         NOT NULL,
    assistant_id    UUID         NOT NULL,
    title           VARCHAR(100) NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_message_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version         BIGINT       NOT NULL DEFAULT 0,

    CONSTRAINT uq_conversations_tenant_conversation UNIQUE (tenant_id, conversation_id),
    CONSTRAINT uq_conversations_owner UNIQUE (tenant_id, conversation_id, user_id),
    CONSTRAINT fk_conversations_member FOREIGN KEY (tenant_id, user_id)
        REFERENCES identity.tenant_users (tenant_id, user_id) ON DELETE RESTRICT,
    CONSTRAINT fk_conversations_assistant FOREIGN KEY (tenant_id, assistant_id)
        REFERENCES assistant.assistants (tenant_id, assistant_id) ON DELETE RESTRICT,
    CONSTRAINT ck_conversations_title CHECK (title = btrim(title) AND char_length(title) BETWEEN 1 AND 100 AND title !~ '[[:cntrl:]]')
);

CREATE INDEX idx_conversations_owner_recent ON conversation.conversations (tenant_id, user_id, last_message_at DESC, conversation_id);
CREATE INDEX idx_conversations_owner_assistant ON conversation.conversations (tenant_id, user_id, assistant_id, last_message_at DESC);
CREATE INDEX idx_conversations_assistant ON conversation.conversations (tenant_id, assistant_id);

CREATE TRIGGER trg_conversations_set_updated_at
    BEFORE UPDATE ON conversation.conversations
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

-- ---------------------------------------------------------------------------------------------------------------------
-- messages
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE conversation.messages (
    message_id               UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    seq                      BIGINT       GENERATED ALWAYS AS IDENTITY,
    tenant_id                UUID         NOT NULL,
    conversation_id          UUID         NOT NULL,
    user_id                  UUID         NOT NULL,
    role                     VARCHAR(10)  NOT NULL,
    -- the question, or the answer text (for an abstention: the assistant's "not enough evidence" message)
    content                  TEXT         NOT NULL,
    status                   VARCHAR(10)  NOT NULL,
    answer_status            VARCHAR(30),
    error_code               VARCHAR(60),
    in_reply_to              UUID,
    -- what produced the answer; recorded for each answer because the live version can change between questions (I-03)
    assistant_version_number INTEGER,
    provider_code            VARCHAR(50),
    model_code               VARCHAR(200),
    input_tokens             BIGINT,
    output_tokens            BIGINT,
    latency_ms               BIGINT,
    trace_id                 VARCHAR(100),
    created_at               TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at               TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT uq_messages_tenant_message UNIQUE (tenant_id, message_id),
    CONSTRAINT uq_messages_owner UNIQUE (tenant_id, message_id, user_id),
    CONSTRAINT uq_messages_conversation_message UNIQUE (tenant_id, conversation_id, message_id),
    CONSTRAINT fk_messages_conversation FOREIGN KEY (tenant_id, conversation_id, user_id)
        REFERENCES conversation.conversations (tenant_id, conversation_id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_messages_reply_to FOREIGN KEY (tenant_id, conversation_id, in_reply_to)
        REFERENCES conversation.messages (tenant_id, conversation_id, message_id) ON DELETE CASCADE,
    CONSTRAINT ck_messages_role CHECK (role IN ('USER', 'ASSISTANT')),
    CONSTRAINT ck_messages_status CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED')),
    CONSTRAINT ck_messages_answer_status CHECK (answer_status IS NULL OR answer_status IN ('GROUNDED', 'PARTIAL', 'INSUFFICIENT_EVIDENCE', 'ERROR')),
    CONSTRAINT ck_messages_content_size CHECK (char_length(content) <= 50000),
    CONSTRAINT ck_messages_numbers CHECK (
        (input_tokens IS NULL OR input_tokens >= 0) AND (output_tokens IS NULL OR output_tokens >= 0)
        AND (latency_ms IS NULL OR latency_ms >= 0) AND (assistant_version_number IS NULL OR assistant_version_number >= 1)),
    -- a question is complete at once and carries nothing about answers
    CONSTRAINT ck_messages_user_shape CHECK (role <> 'USER' OR (
        status = 'COMPLETED' AND char_length(btrim(content)) > 0 AND answer_status IS NULL AND error_code IS NULL
        AND in_reply_to IS NULL AND assistant_version_number IS NULL AND provider_code IS NULL AND model_code IS NULL
        AND input_tokens IS NULL AND output_tokens IS NULL AND latency_ms IS NULL)),
    -- an answer always answers one question and always names the version that produced it
    CONSTRAINT ck_messages_assistant_shape CHECK (role <> 'ASSISTANT' OR (
        in_reply_to IS NOT NULL AND assistant_version_number IS NOT NULL AND (
            (status = 'PENDING' AND content = '' AND answer_status IS NULL AND error_code IS NULL)
            OR (status = 'COMPLETED' AND char_length(btrim(content)) > 0
                AND answer_status IN ('GROUNDED', 'PARTIAL', 'INSUFFICIENT_EVIDENCE') AND error_code IS NULL)
            OR (status = 'FAILED' AND content = '' AND answer_status = 'ERROR' AND error_code IS NOT NULL)))),
    CONSTRAINT ck_messages_error_code CHECK (error_code IS NULL OR error_code ~ '^[A-Z][A-Z0-9_]{1,59}$')
);

CREATE INDEX idx_messages_conversation ON conversation.messages (tenant_id, conversation_id, seq);
-- one answer row per question, and at most one question in flight per conversation (I-09, I-10)
CREATE UNIQUE INDEX uq_messages_one_answer ON conversation.messages (in_reply_to) WHERE role = 'ASSISTANT';
CREATE UNIQUE INDEX uq_messages_one_pending ON conversation.messages (conversation_id) WHERE role = 'ASSISTANT' AND status = 'PENDING';

CREATE TRIGGER trg_messages_set_updated_at
    BEFORE UPDATE ON conversation.messages
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

-- An answer must answer a question (a USER message), and an answer may only change while it is PENDING or FAILED. Questions and
-- finished answers are history: they never change (only deleting the whole conversation removes them).
CREATE FUNCTION conversation.guard_messages() RETURNS trigger
    LANGUAGE plpgsql AS $$
DECLARE
    target_role VARCHAR(10);
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.role = 'ASSISTANT' THEN
            SELECT m.role INTO target_role FROM conversation.messages m
            WHERE m.tenant_id = NEW.tenant_id AND m.conversation_id = NEW.conversation_id AND m.message_id = NEW.in_reply_to;
            IF target_role IS DISTINCT FROM 'USER' THEN
                RAISE EXCEPTION 'An answer must reply to a question of the same conversation' USING ERRCODE = 'check_violation';
            END IF;
        END IF;
        RETURN NEW;
    END IF;
    IF OLD.role <> 'ASSISTANT' OR OLD.status NOT IN ('PENDING', 'FAILED') THEN
        RAISE EXCEPTION 'A question or a finished answer cannot be changed (message %)', OLD.message_id USING ERRCODE = 'check_violation';
    END IF;
    IF NEW.message_id <> OLD.message_id OR NEW.seq <> OLD.seq OR NEW.tenant_id <> OLD.tenant_id
       OR NEW.conversation_id <> OLD.conversation_id OR NEW.user_id <> OLD.user_id OR NEW.role <> OLD.role
       OR NEW.in_reply_to IS DISTINCT FROM OLD.in_reply_to OR NEW.created_at <> OLD.created_at THEN
        RAISE EXCEPTION 'The identity of a message cannot be changed' USING ERRCODE = 'check_violation';
    END IF;
    -- a failed answer must take the in-flight slot (PENDING) again before it can complete
    IF OLD.status = 'FAILED' AND NEW.status = 'COMPLETED' THEN
        RAISE EXCEPTION 'A failed answer must be retried (PENDING) before it can complete' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_messages_guard
    BEFORE INSERT OR UPDATE ON conversation.messages
    FOR EACH ROW EXECUTE FUNCTION conversation.guard_messages();

-- ---------------------------------------------------------------------------------------------------------------------
-- message_sources: which passages an answer is based on (references only, never the text)
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE conversation.message_sources (
    tenant_id        UUID             NOT NULL,
    message_id       UUID             NOT NULL,
    user_id          UUID             NOT NULL,
    rank             INTEGER          NOT NULL,
    chunk_id         UUID             NOT NULL,
    document_id      UUID             NOT NULL,
    document_version INTEGER          NOT NULL,
    page_number      INTEGER,
    section_path     TEXT,
    score            DOUBLE PRECISION NOT NULL,

    PRIMARY KEY (message_id, rank),
    CONSTRAINT fk_message_sources_message FOREIGN KEY (tenant_id, message_id, user_id)
        REFERENCES conversation.messages (tenant_id, message_id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_message_sources_document FOREIGN KEY (tenant_id, document_id)
        REFERENCES knowledge.documents (tenant_id, document_id) ON DELETE RESTRICT,
    CONSTRAINT ck_message_sources_rank CHECK (rank BETWEEN 1 AND 50),
    CONSTRAINT ck_message_sources_version CHECK (document_version >= 1),
    CONSTRAINT ck_message_sources_page CHECK (page_number IS NULL OR page_number >= 1),
    CONSTRAINT ck_message_sources_score CHECK (score BETWEEN -1 AND 1)
);

CREATE INDEX idx_message_sources_document ON conversation.message_sources (tenant_id, document_id);

CREATE FUNCTION conversation.guard_message_sources() RETURNS trigger
    LANGUAGE plpgsql AS $$
DECLARE
    m_role VARCHAR(10);
    m_status VARCHAR(10);
BEGIN
    SELECT m.role, m.status INTO m_role, m_status FROM conversation.messages m
    WHERE m.tenant_id = NEW.tenant_id AND m.message_id = NEW.message_id;
    IF m_role IS DISTINCT FROM 'ASSISTANT' OR m_status IS DISTINCT FROM 'COMPLETED' THEN
        RAISE EXCEPTION 'Sources belong to a completed answer' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_message_sources_guard
    BEFORE INSERT ON conversation.message_sources
    FOR EACH ROW EXECUTE FUNCTION conversation.guard_message_sources();

-- ---------------------------------------------------------------------------------------------------------------------
-- message_feedback: one rating per answer, by the owner of the conversation
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE conversation.message_feedback (
    message_id UUID         PRIMARY KEY,
    tenant_id  UUID         NOT NULL,
    user_id    UUID         NOT NULL,
    rating     VARCHAR(10)  NOT NULL,
    comment    TEXT,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT fk_message_feedback_message FOREIGN KEY (tenant_id, message_id, user_id)
        REFERENCES conversation.messages (tenant_id, message_id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_message_feedback_rating CHECK (rating IN ('UP', 'DOWN')),
    CONSTRAINT ck_message_feedback_comment CHECK (comment IS NULL OR (char_length(comment) BETWEEN 1 AND 1000 AND comment = btrim(comment)))
);

CREATE TRIGGER trg_message_feedback_set_updated_at
    BEFORE UPDATE ON conversation.message_feedback
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

CREATE FUNCTION conversation.guard_message_feedback() RETURNS trigger
    LANGUAGE plpgsql AS $$
DECLARE
    m_role VARCHAR(10);
    m_status VARCHAR(10);
BEGIN
    SELECT m.role, m.status INTO m_role, m_status FROM conversation.messages m
    WHERE m.tenant_id = NEW.tenant_id AND m.message_id = NEW.message_id;
    IF m_role IS DISTINCT FROM 'ASSISTANT' OR m_status IS DISTINCT FROM 'COMPLETED' THEN
        RAISE EXCEPTION 'Feedback can only be given on a completed answer' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_message_feedback_guard
    BEFORE INSERT ON conversation.message_feedback
    FOR EACH ROW EXECUTE FUNCTION conversation.guard_message_feedback();
