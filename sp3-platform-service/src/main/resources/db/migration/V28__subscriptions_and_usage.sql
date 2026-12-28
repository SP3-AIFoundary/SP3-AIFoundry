-- EPIC-10 / V28: subscription plans, tenant subscriptions, model-usage records, daily usage totals and per-minute request counters.
--
-- Decisions U-01..U-16 (approved as defaults). Meaning, in plain words:
--   * A plan is a named set of limits stored as a small JSON object (limits_json), so changing a number or adding a limit key never
--     needs a migration. The database checks the shape (keys are lower_snake_case names, values are whole numbers >= 0, and
--     overage_policy is BLOCK or ALLOW); the application checks which key names are known. A key that is absent means "no limit from
--     the plan" (U-03). No real plan, price or billing field exists: the only plan shipped is DEFAULT, holding today's platform-wide
--     limits (1000 documents, 5 GB, 50 assistants) and no token cap (U-01, U-02).
--   * A tenant has at most one current subscription (TRIAL, ACTIVE or SUSPENDED) pointing at a plan, with optional per-tenant limit
--     overrides. Existing tenants are moved to DEFAULT with no change in behaviour (U-16). A tenant without a current subscription
--     is treated as being on DEFAULT by the application (U-03).
--   * usage.usage_records is append-only: one row per model request, rejected request or connection test. It holds ids, counts and
--     codes only, never a question, answer, passage, vector or credential. The cost estimate is stored with the row (from the
--     catalogue price of that moment) so later price edits never rewrite history; a model without prices gives cost_known = false,
--     never zero (U-11).
--   * usage.usage_daily holds the same facts added up per UTC day, tenant, kind, user, assistant and model. The application writes it
--     in the same transaction as the record, so reports and quota checks read a small table (U-04 calendar month in UTC).
--   * usage.rate_counters counts requests per user and minute in the database so a per-user rate limit is correct with several
--     application instances (U-08).
-- Nothing in these tables is ever written to logs or audit details beyond ids, key names and numbers.

CREATE SCHEMA IF NOT EXISTS usage;

-- ---------------------------------------------------------------------------------------------------------------------
-- limit objects
-- ---------------------------------------------------------------------------------------------------------------------
CREATE FUNCTION platform.valid_limits(limits JSONB) RETURNS BOOLEAN
    LANGUAGE sql IMMUTABLE AS $$
    SELECT jsonb_typeof(limits) = 'object' AND NOT EXISTS (
        SELECT 1 FROM jsonb_each(limits) e
        WHERE e.key !~ '^[a-z][a-z0-9_]{1,59}$'
           OR NOT (
                (e.key = 'overage_policy' AND jsonb_typeof(e.value) = 'string' AND (e.value #>> '{}') IN ('BLOCK', 'ALLOW'))
             OR (e.key <> 'overage_policy' AND jsonb_typeof(e.value) = 'number' AND (e.value #>> '{}') ~ '^[0-9]{1,15}$')));
$$;

-- ---------------------------------------------------------------------------------------------------------------------
-- plans
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE platform.subscription_plans (
    plan_id     UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    code        VARCHAR(50)  NOT NULL,
    name        VARCHAR(100) NOT NULL,
    description VARCHAR(1000),
    limits_json JSONB        NOT NULL DEFAULT '{}'::jsonb,
    status      VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE',
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- NULL = created by the system (the DEFAULT plan below)
    created_by  UUID         REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    updated_by  UUID         REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    version     BIGINT       NOT NULL DEFAULT 0,

    CONSTRAINT uq_subscription_plans_code UNIQUE (code),
    CONSTRAINT ck_subscription_plans_code CHECK (code ~ '^[A-Z][A-Z0-9_]{1,49}$'),
    CONSTRAINT ck_subscription_plans_name CHECK (name = btrim(name) AND char_length(name) BETWEEN 1 AND 100 AND name !~ '[[:cntrl:]]'),
    CONSTRAINT ck_subscription_plans_status CHECK (status IN ('ACTIVE', 'RETIRED')),
    CONSTRAINT ck_subscription_plans_limits CHECK (platform.valid_limits(limits_json))
);

CREATE TRIGGER trg_subscription_plans_set_updated_at
    BEFORE UPDATE ON platform.subscription_plans
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

-- A plan code never changes (subscriptions, audit and reports refer to it) and the DEFAULT plan, the fallback of every tenant,
-- can never be retired.
CREATE FUNCTION platform.guard_subscription_plans() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.plan_id <> OLD.plan_id OR NEW.code <> OLD.code THEN
        RAISE EXCEPTION 'The code of a plan cannot be changed' USING ERRCODE = 'check_violation';
    END IF;
    IF OLD.code = 'DEFAULT' AND NEW.status <> 'ACTIVE' THEN
        RAISE EXCEPTION 'The DEFAULT plan cannot be retired' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_subscription_plans_guard
    BEFORE UPDATE ON platform.subscription_plans
    FOR EACH ROW EXECUTE FUNCTION platform.guard_subscription_plans();

INSERT INTO platform.subscription_plans (code, name, description, limits_json) VALUES
    ('DEFAULT', 'Default', 'Platform-wide limits that apply until a plan is assigned. Not a commercial plan.',
     '{"max_documents": 1000, "max_storage_bytes": 5368709120, "max_assistants": 50}'::jsonb);

-- ---------------------------------------------------------------------------------------------------------------------
-- subscriptions
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE platform.subscriptions (
    subscription_id       UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id             UUID        NOT NULL REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    plan_id               UUID        NOT NULL REFERENCES platform.subscription_plans (plan_id) ON DELETE RESTRICT,
    status                VARCHAR(10) NOT NULL DEFAULT 'ACTIVE',
    start_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    end_at                TIMESTAMPTZ,
    -- limits that replace the plan's value for this tenant only (a negotiated exception); same shape as the plan's limits
    limit_overrides_json  JSONB       NOT NULL DEFAULT '{}'::jsonb,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_by            UUID        REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    updated_by            UUID        REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    version               BIGINT      NOT NULL DEFAULT 0,

    CONSTRAINT ck_subscriptions_status CHECK (status IN ('TRIAL', 'ACTIVE', 'SUSPENDED', 'ENDED')),
    CONSTRAINT ck_subscriptions_period CHECK (end_at IS NULL OR end_at > start_at),
    CONSTRAINT ck_subscriptions_ended CHECK (status <> 'ENDED' OR end_at IS NOT NULL),
    CONSTRAINT ck_subscriptions_overrides CHECK (platform.valid_limits(limit_overrides_json))
);

-- at most one current subscription per tenant; ended ones are history
CREATE UNIQUE INDEX uq_subscriptions_current ON platform.subscriptions (tenant_id) WHERE status IN ('TRIAL', 'ACTIVE', 'SUSPENDED');
CREATE INDEX idx_subscriptions_tenant ON platform.subscriptions (tenant_id, start_at DESC);
CREATE INDEX idx_subscriptions_plan ON platform.subscriptions (plan_id);

CREATE TRIGGER trg_subscriptions_set_updated_at
    BEFORE UPDATE ON platform.subscriptions
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

CREATE FUNCTION platform.guard_subscriptions() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.subscription_id <> OLD.subscription_id OR NEW.tenant_id <> OLD.tenant_id THEN
        RAISE EXCEPTION 'The tenant of a subscription cannot be changed' USING ERRCODE = 'check_violation';
    END IF;
    IF OLD.status = 'ENDED' THEN
        RAISE EXCEPTION 'An ended subscription is history and cannot be changed' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_subscriptions_guard
    BEFORE UPDATE ON platform.subscriptions
    FOR EACH ROW EXECUTE FUNCTION platform.guard_subscriptions();

-- Existing tenants keep today's behaviour: they move to the DEFAULT plan (U-16). A closed tenant gets an already ended one.
INSERT INTO platform.subscriptions (tenant_id, plan_id, status, start_at, end_at)
SELECT t.tenant_id, p.plan_id,
       CASE WHEN t.status = 'CLOSED' THEN 'ENDED' ELSE 'ACTIVE' END,
       t.created_at,
       CASE WHEN t.status = 'CLOSED' THEN greatest(t.updated_at, t.created_at + interval '1 second') END
FROM platform.tenants t CROSS JOIN platform.subscription_plans p
WHERE p.code = 'DEFAULT';

-- ---------------------------------------------------------------------------------------------------------------------
-- usage records (append-only)
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE usage.usage_records (
    usage_id       UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id      UUID          NOT NULL REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    -- the person and assistant behind the request, when there is one (indexing and tests may have none); no foreign keys on
    -- purpose: a usage record is history and must stay valid whatever happens to those rows
    user_id        UUID,
    assistant_id   UUID,
    kind           VARCHAR(20)   NOT NULL,
    provider_code  VARCHAR(50),
    model_code     VARCHAR(200),
    input_tokens   BIGINT        NOT NULL DEFAULT 0,
    output_tokens  BIGINT        NOT NULL DEFAULT 0,
    -- false when the provider returned no token counts: the zeros then mean "unknown", and nothing is guessed (risk 3)
    tokens_reported BOOLEAN      NOT NULL DEFAULT FALSE,
    status         VARCHAR(10)   NOT NULL,
    error_code     VARCHAR(60),
    latency_ms     BIGINT,
    estimated_cost NUMERIC(18,8),
    cost_currency  CHAR(3),
    cost_known     BOOLEAN       NOT NULL DEFAULT FALSE,
    trace_id       VARCHAR(100),
    occurred_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),

    CONSTRAINT ck_usage_records_kind CHECK (kind IN ('CHAT', 'EMBEDDING_INDEX', 'EMBEDDING_QUERY', 'TEST')),
    CONSTRAINT ck_usage_records_status CHECK (status IN ('SUCCESS', 'FAILED', 'REJECTED')),
    CONSTRAINT ck_usage_records_numbers CHECK (input_tokens >= 0 AND output_tokens >= 0 AND (latency_ms IS NULL OR latency_ms >= 0)),
    CONSTRAINT ck_usage_records_error_code CHECK (error_code IS NULL OR error_code ~ '^[A-Z][A-Z0-9_]{1,59}$'),
    -- an error code goes with a failure or a rejection and with nothing else
    CONSTRAINT ck_usage_records_error_status CHECK ((status = 'SUCCESS') = (error_code IS NULL)),
    -- a rejected request never reached a model: no tokens, no cost
    CONSTRAINT ck_usage_records_rejected CHECK (status <> 'REJECTED' OR (input_tokens = 0 AND output_tokens = 0 AND NOT tokens_reported AND NOT cost_known)),
    CONSTRAINT ck_usage_records_unreported CHECK (tokens_reported OR (input_tokens = 0 AND output_tokens = 0)),
    -- a cost is either fully known (amount and currency) or entirely absent
    CONSTRAINT ck_usage_records_cost CHECK (
        (cost_known AND estimated_cost IS NOT NULL AND estimated_cost >= 0 AND cost_currency IS NOT NULL AND cost_currency ~ '^[A-Z]{3}$')
        OR (NOT cost_known AND estimated_cost IS NULL AND cost_currency IS NULL))
);

CREATE INDEX idx_usage_records_tenant_time ON usage.usage_records (tenant_id, occurred_at DESC);
CREATE INDEX idx_usage_records_tenant_user_time ON usage.usage_records (tenant_id, user_id, occurred_at DESC);

CREATE FUNCTION usage.reject_usage_record_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Usage records are append-only' USING ERRCODE = 'check_violation';
END;
$$;

CREATE TRIGGER trg_usage_records_append_only
    BEFORE UPDATE OR DELETE ON usage.usage_records
    FOR EACH ROW EXECUTE FUNCTION usage.reject_usage_record_change();

-- ---------------------------------------------------------------------------------------------------------------------
-- daily totals
-- ---------------------------------------------------------------------------------------------------------------------
-- "No user", "no assistant", "no model" and "no currency" are stored as the all-zero UUID or the empty string so that they can be
-- part of the primary key and the application can upsert with ON CONFLICT.
CREATE TABLE usage.usage_daily (
    tenant_id             UUID          NOT NULL REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    day                   DATE          NOT NULL,
    kind                  VARCHAR(20)   NOT NULL,
    user_id               UUID          NOT NULL DEFAULT '00000000-0000-0000-0000-000000000000',
    assistant_id          UUID          NOT NULL DEFAULT '00000000-0000-0000-0000-000000000000',
    provider_code         VARCHAR(50)   NOT NULL DEFAULT '',
    model_code            VARCHAR(200)  NOT NULL DEFAULT '',
    cost_currency         VARCHAR(3)    NOT NULL DEFAULT '',
    -- requests that reached a model (SUCCESS or FAILED); rejected ones are counted apart
    requests              BIGINT        NOT NULL DEFAULT 0,
    failures              BIGINT        NOT NULL DEFAULT 0,
    rejections            BIGINT        NOT NULL DEFAULT 0,
    input_tokens          BIGINT        NOT NULL DEFAULT 0,
    output_tokens         BIGINT        NOT NULL DEFAULT 0,
    -- requests whose provider returned no token counts (the token totals are then a lower bound)
    unreported_requests   BIGINT        NOT NULL DEFAULT 0,
    -- sum of the known estimates in cost_currency, and how many requests had no price to estimate from
    estimated_cost        NUMERIC(20,8) NOT NULL DEFAULT 0,
    unknown_cost_requests BIGINT        NOT NULL DEFAULT 0,
    latency_ms_total      BIGINT        NOT NULL DEFAULT 0,
    updated_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),

    PRIMARY KEY (tenant_id, day, kind, user_id, assistant_id, provider_code, model_code, cost_currency),
    CONSTRAINT ck_usage_daily_kind CHECK (kind IN ('CHAT', 'EMBEDDING_INDEX', 'EMBEDDING_QUERY', 'TEST')),
    CONSTRAINT ck_usage_daily_currency CHECK (cost_currency = '' OR cost_currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_usage_daily_numbers CHECK (
        requests >= 0 AND failures >= 0 AND rejections >= 0 AND input_tokens >= 0 AND output_tokens >= 0
        AND unreported_requests >= 0 AND estimated_cost >= 0 AND unknown_cost_requests >= 0 AND latency_ms_total >= 0
        AND failures <= requests AND unreported_requests <= requests AND unknown_cost_requests <= requests),
    -- known costs always have a currency; with no currency every request is "cost unknown" and the sum is zero
    CONSTRAINT ck_usage_daily_cost_currency CHECK (cost_currency <> '' OR estimated_cost = 0)
);

CREATE INDEX idx_usage_daily_user ON usage.usage_daily (tenant_id, user_id, day);

CREATE TRIGGER trg_usage_daily_set_updated_at
    BEFORE UPDATE ON usage.usage_daily
    FOR EACH ROW EXECUTE FUNCTION platform.set_updated_at();

-- ---------------------------------------------------------------------------------------------------------------------
-- per-user, per-minute request counters (rate limit)
-- ---------------------------------------------------------------------------------------------------------------------
CREATE TABLE usage.rate_counters (
    tenant_id     UUID        NOT NULL REFERENCES platform.tenants (tenant_id) ON DELETE CASCADE,
    user_id       UUID        NOT NULL,
    window_start  TIMESTAMPTZ NOT NULL,
    request_count INTEGER     NOT NULL DEFAULT 0,

    PRIMARY KEY (tenant_id, user_id, window_start),
    CONSTRAINT ck_rate_counters_count CHECK (request_count >= 0),
    CONSTRAINT ck_rate_counters_window CHECK (window_start = date_trunc('minute', window_start))
);

CREATE INDEX idx_rate_counters_window ON usage.rate_counters (window_start);
