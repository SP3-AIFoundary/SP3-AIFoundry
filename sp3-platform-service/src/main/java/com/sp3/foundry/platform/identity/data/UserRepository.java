package com.sp3.foundry.platform.identity.data;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {

    private static final String COLUMNS = "user_id, email, display_name, user_type, status, password_hash, "
            + "must_change_password, failed_login_count, locked_until";

    private static final RowMapper<UserRow> MAPPER = (rs, n) -> new UserRow(
            Db.uuid(rs, "user_id"), rs.getString("email"), rs.getString("display_name"), rs.getString("user_type"),
            rs.getString("status"), rs.getString("password_hash"), rs.getBoolean("must_change_password"),
            rs.getInt("failed_login_count"), Db.instant(rs, "locked_until"));

    private final JdbcClient jdbc;

    public UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<UserRow> findByEmail(String normalisedEmail) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM identity.users WHERE email = :email")
                .param("email", normalisedEmail).query(MAPPER).optional();
    }

    public Optional<UserRow> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM identity.users WHERE user_id = :id")
                .param("id", id).query(MAPPER).optional();
    }

    public Optional<UserRow> findByIdForUpdate(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM identity.users WHERE user_id = :id FOR UPDATE")
                .param("id", id).query(MAPPER).optional();
    }

    public boolean existsPlatformUser() {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM identity.users WHERE user_type = 'PLATFORM')")
                .query(Boolean.class).single();
    }

    /** Inserts an ACTIVE platform operator (bootstrap). */
    public UUID insertActive(String email, String displayName, String userType, String passwordHash,
                             boolean mustChangePassword, Instant now) {
        return jdbc.sql("INSERT INTO identity.users (email, display_name, user_type, status, password_hash, "
                        + "must_change_password, password_changed_at) "
                        + "VALUES (:email, :name, :type, 'ACTIVE', :hash, :must, :now) RETURNING user_id")
                .param("email", email).param("name", displayName).param("type", userType)
                .param("hash", passwordHash).param("must", mustChangePassword).param("now", Db.ts(now))
                .query(UUID.class).single();
    }

    /** Inserts an INVITED account (no credentials yet; the invitee sets the password when accepting). */
    public UUID insertInvited(String email, String displayName, String userType, UUID createdBy) {
        return jdbc.sql("INSERT INTO identity.users (email, display_name, user_type, status, created_by, updated_by) "
                        + "VALUES (:email, :name, :type, 'INVITED', CAST(:by AS uuid), CAST(:by AS uuid)) RETURNING user_id")
                .param("email", email).param("name", displayName).param("type", userType)
                .param("by", createdBy == null ? null : createdBy.toString())
                .query(UUID.class).single();
    }

    /** Changes the account status. Callers guarantee the combination satisfies the table constraints. */
    public void setStatus(UUID id, String status, UUID updatedBy) {
        jdbc.sql("UPDATE identity.users SET status = :status, updated_by = CAST(:by AS uuid), version = version + 1 "
                        + "WHERE user_id = :id")
                .param("status", status).param("by", updatedBy == null ? null : updatedBy.toString()).param("id", id).update();
    }

    /** Adds one failed attempt and locks the account when the limit is reached. Returns true if now locked. */
    public boolean recordFailedLogin(UUID id, Instant now, int maxFailures, java.time.Duration lockout) {
        return jdbc.sql("UPDATE identity.users SET failed_login_count = failed_login_count + 1, version = version + 1, "
                        + "locked_until = CASE WHEN failed_login_count + 1 >= :max THEN CAST(:until AS timestamptz) "
                        + "ELSE locked_until END WHERE user_id = :id "
                        + "RETURNING (failed_login_count >= :max)")
                .param("max", maxFailures).param("until", Db.ts(now.plus(lockout))).param("id", id)
                .query(Boolean.class).single();
    }

    public void clearFailures(UUID id) {
        jdbc.sql("UPDATE identity.users SET failed_login_count = 0, locked_until = NULL, version = version + 1 "
                + "WHERE user_id = :id").param("id", id).update();
    }

    public void recordSuccessfulLogin(UUID id, Instant now) {
        jdbc.sql("UPDATE identity.users SET failed_login_count = 0, locked_until = NULL, last_login_at = :now, "
                + "version = version + 1 WHERE user_id = :id").param("now", Db.ts(now)).param("id", id).update();
    }

    /** Sets a new password for an ACTIVE user. */
    public void setPassword(UUID id, String passwordHash, boolean mustChange, Instant now) {
        jdbc.sql("UPDATE identity.users SET password_hash = :hash, must_change_password = :must, "
                        + "password_changed_at = :now, failed_login_count = 0, locked_until = NULL, "
                        + "version = version + 1 WHERE user_id = :id")
                .param("hash", passwordHash).param("must", mustChange).param("now", Db.ts(now)).param("id", id).update();
    }

    /** INVITED -> ACTIVE with credentials in one statement (the table requires both together). */
    public void activateWithPassword(UUID id, String passwordHash, Instant now) {
        jdbc.sql("UPDATE identity.users SET status = 'ACTIVE', password_hash = :hash, must_change_password = FALSE, "
                        + "password_changed_at = :now, version = version + 1 WHERE user_id = :id AND status = 'INVITED'")
                .param("hash", passwordHash).param("now", Db.ts(now)).param("id", id).update();
    }
}
