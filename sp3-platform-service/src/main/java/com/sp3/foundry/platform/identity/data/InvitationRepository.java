package com.sp3.foundry.platform.identity.data;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Invitations are stored by SHA-256 hash only; the plain token exists only in the link sent to the invitee. */
@Repository
public class InvitationRepository {

    public record InvitationRow(UUID id, UUID userId, UUID tenantId, String status, Instant expiresAt) {}

    private final JdbcClient jdbc;

    public InvitationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Locks the row so two concurrent acceptances cannot both succeed. */
    public Optional<InvitationRow> findByHashForUpdate(String tokenHash) {
        return jdbc.sql("SELECT invitation_id, user_id, tenant_id, status, expires_at FROM identity.invitations "
                        + "WHERE token_hash = :hash FOR UPDATE")
                .param("hash", tokenHash)
                .query((rs, n) -> new InvitationRow(Db.uuid(rs, "invitation_id"), Db.uuid(rs, "user_id"),
                        Db.uuid(rs, "tenant_id"), rs.getString("status"), Db.instant(rs, "expires_at")))
                .optional();
    }

    /** Revokes the open invitation of a user in a tenant (tenantId null = platform operator). */
    public int revokePending(UUID userId, UUID tenantId, Instant now) {
        return jdbc.sql("UPDATE identity.invitations SET status = 'REVOKED', revoked_at = :now "
                        + "WHERE user_id = :user AND status = 'PENDING' "
                        + "AND tenant_id IS NOT DISTINCT FROM CAST(:tenant AS uuid)")
                .param("now", Db.ts(now)).param("user", userId).param("tenant", tenantId == null ? null : tenantId.toString())
                .update();
    }

    public UUID insertPending(UUID userId, UUID tenantId, String tokenHash, Instant expiresAt, UUID createdBy) {
        return jdbc.sql("INSERT INTO identity.invitations (user_id, tenant_id, token_hash, expires_at, created_by) "
                        + "VALUES (:user, CAST(:tenant AS uuid), :hash, :expires, CAST(:by AS uuid)) RETURNING invitation_id")
                .param("user", userId).param("tenant", tenantId == null ? null : tenantId.toString())
                .param("hash", tokenHash).param("expires", Db.ts(expiresAt))
                .param("by", createdBy == null ? null : createdBy.toString())
                .query(UUID.class).single();
    }

    public void markAccepted(UUID invitationId, Instant now) {
        jdbc.sql("UPDATE identity.invitations SET status = 'ACCEPTED', accepted_at = :now WHERE invitation_id = :id")
                .param("now", Db.ts(now)).param("id", invitationId).update();
    }
}
