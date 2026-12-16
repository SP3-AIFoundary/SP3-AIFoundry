-- EPIC-02 / V7: invitations (onboarding flows 1 and 2) and refresh tokens (FR-IAM-005, decisions A-01/A-02).
-- Only SHA-256 hashes of the secret values are stored. The plain values exist only in the invitation link /
-- the refresh cookie and are never persisted or logged.

CREATE TABLE identity.invitations (
    invitation_id UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id       UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    -- NULL for the invitation of a platform operator.
    tenant_id     UUID         REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    token_hash    CHAR(64)     NOT NULL,
    status        VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    expires_at    TIMESTAMPTZ  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by    UUID         REFERENCES identity.users (user_id),
    accepted_at   TIMESTAMPTZ,
    revoked_at    TIMESTAMPTZ,

    CONSTRAINT uq_invitations_token_hash UNIQUE (token_hash),
    CONSTRAINT ck_invitations_token_hash CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_invitations_status CHECK (status IN ('PENDING', 'ACCEPTED', 'REVOKED')),
    CONSTRAINT ck_invitations_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_invitations_state_timestamps CHECK (
        (status = 'ACCEPTED' AND accepted_at IS NOT NULL AND revoked_at IS NULL)
        OR (status = 'REVOKED' AND revoked_at IS NOT NULL AND accepted_at IS NULL)
        OR (status = 'PENDING' AND accepted_at IS NULL AND revoked_at IS NULL)
    )
);

COMMENT ON TABLE identity.invitations IS 'EXPIRED is not stored: a PENDING row with expires_at in the past is expired.';

-- At most one open invitation per user and tenant (re-inviting must revoke the previous one first).
CREATE UNIQUE INDEX uq_invitations_one_pending
    ON identity.invitations (user_id, COALESCE(tenant_id, '00000000-0000-0000-0000-000000000000'::uuid))
    WHERE status = 'PENDING';
CREATE INDEX idx_invitations_tenant ON identity.invitations (tenant_id, created_at DESC);

CREATE TABLE identity.refresh_tokens (
    token_id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             UUID         NOT NULL REFERENCES identity.users (user_id) ON DELETE RESTRICT,
    -- Active tenant of the session; NULL for platform operators.
    tenant_id           UUID         REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    -- All tokens descending from one login share a family: reuse of a rotated token revokes the whole family.
    family_id           UUID         NOT NULL,
    token_hash          CHAR(64)     NOT NULL,
    issued_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at          TIMESTAMPTZ  NOT NULL,
    absolute_expires_at TIMESTAMPTZ  NOT NULL,
    rotated_at          TIMESTAMPTZ,
    revoked_at          TIMESTAMPTZ,
    revoked_reason      VARCHAR(50),

    CONSTRAINT uq_refresh_tokens_token_hash UNIQUE (token_hash),
    CONSTRAINT ck_refresh_tokens_token_hash CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_refresh_tokens_expiry CHECK (expires_at > issued_at AND absolute_expires_at >= expires_at),
    CONSTRAINT ck_refresh_tokens_revoked_reason CHECK (revoked_at IS NOT NULL OR revoked_reason IS NULL)
);

CREATE INDEX idx_refresh_tokens_user ON identity.refresh_tokens (user_id) WHERE revoked_at IS NULL;
CREATE INDEX idx_refresh_tokens_family ON identity.refresh_tokens (family_id);
CREATE INDEX idx_refresh_tokens_expiry ON identity.refresh_tokens (absolute_expires_at);
