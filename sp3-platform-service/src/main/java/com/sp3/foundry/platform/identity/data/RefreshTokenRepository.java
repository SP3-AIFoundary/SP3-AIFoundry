package com.sp3.foundry.platform.identity.data;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Refresh tokens are stored by SHA-256 hash only. A "family" is every token descending from one login. */
@Repository
public class RefreshTokenRepository {

    public record TokenRow(UUID id, UUID userId, UUID tenantId, UUID familyId, Instant expiresAt,
                           Instant absoluteExpiresAt, Instant rotatedAt, Instant revokedAt) {}

    private final JdbcClient jdbc;

    public RefreshTokenRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID userId, UUID tenantId, UUID familyId, String tokenHash, Instant issuedAt,
                       Instant expiresAt, Instant absoluteExpiresAt) {
        jdbc.sql("INSERT INTO identity.refresh_tokens (user_id, tenant_id, family_id, token_hash, issued_at, "
                        + "expires_at, absolute_expires_at) VALUES (:user, CAST(:tenant AS uuid), :family, :hash, "
                        + ":issued, :expires, :absolute)")
                .param("user", userId).param("tenant", tenantId == null ? null : tenantId.toString())
                .param("family", familyId).param("hash", tokenHash).param("issued", Db.ts(issuedAt))
                .param("expires", Db.ts(expiresAt)).param("absolute", Db.ts(absoluteExpiresAt)).update();
    }

    /** Locks the row: two concurrent refreshes with the same token must not both rotate it. */
    public Optional<TokenRow> findByHashForUpdate(String tokenHash) {
        return jdbc.sql("SELECT token_id, user_id, tenant_id, family_id, expires_at, absolute_expires_at, rotated_at, "
                        + "revoked_at FROM identity.refresh_tokens WHERE token_hash = :hash FOR UPDATE")
                .param("hash", tokenHash)
                .query((rs, n) -> new TokenRow(Db.uuid(rs, "token_id"), Db.uuid(rs, "user_id"), Db.uuid(rs, "tenant_id"),
                        Db.uuid(rs, "family_id"), Db.instant(rs, "expires_at"), Db.instant(rs, "absolute_expires_at"),
                        Db.instant(rs, "rotated_at"), Db.instant(rs, "revoked_at")))
                .optional();
    }

    public void markRotated(UUID tokenId, Instant now) {
        jdbc.sql("UPDATE identity.refresh_tokens SET rotated_at = :now WHERE token_id = :id")
                .param("now", Db.ts(now)).param("id", tokenId).update();
    }

    public void revokeFamily(UUID familyId, Instant now, String reason) {
        jdbc.sql("UPDATE identity.refresh_tokens SET revoked_at = :now, revoked_reason = :reason "
                        + "WHERE family_id = :family AND revoked_at IS NULL")
                .param("now", Db.ts(now)).param("reason", reason).param("family", familyId).update();
    }

    /** Ends the sessions a user holds in one tenant (a user may belong to several). */
    public int revokeAllForUserInTenant(UUID userId, UUID tenantId, Instant now, String reason) {
        return jdbc.sql("UPDATE identity.refresh_tokens SET revoked_at = :now, revoked_reason = :reason "
                        + "WHERE user_id = :user AND tenant_id = :tenant AND revoked_at IS NULL")
                .param("now", Db.ts(now)).param("reason", reason).param("user", userId).param("tenant", tenantId).update();
    }

    public int revokeAllForUser(UUID userId, Instant now, String reason) {
        return jdbc.sql("UPDATE identity.refresh_tokens SET revoked_at = :now, revoked_reason = :reason "
                        + "WHERE user_id = :user AND revoked_at IS NULL")
                .param("now", Db.ts(now)).param("reason", reason).param("user", userId).update();
    }
}
