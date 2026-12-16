package com.sp3.foundry.platform.identity.data;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Queries behind the user- and role-management APIs (EPIC-02 slice 3b). Every tenant-scoped statement filters by the
 * tenant explicitly; row-level security (set by {@link RlsContext}) is a second, independent barrier.
 */
@Repository
public class MembershipRepository {

    /** A tenant member. {@code status} is the membership status, {@code accountStatus} the account's own status. */
    public record MemberRow(UUID userId, String email, String displayName, String accountStatus, String status,
                            Instant joinedAt, Instant lastLoginAt, Instant invitationExpiresAt) {}

    public record PlatformUserRow(UUID userId, String email, String displayName, String status, Instant lastLoginAt,
                                  Instant invitationExpiresAt) {}

    public record RoleInfo(String code, String name, String description, List<String> permissions) {}

    private static final String MEMBER_FROM = " FROM identity.tenant_users tu JOIN identity.users u ON u.user_id = tu.user_id "
            + "WHERE tu.tenant_id = :tenant"
            + " AND (CAST(:status AS text) IS NULL OR tu.status = CAST(:status AS text))"
            + " AND (CAST(:q AS text) IS NULL OR u.email ILIKE CAST(:q AS text) OR u.display_name ILIKE CAST(:q AS text))";

    private static final String MEMBER_SELECT = "SELECT u.user_id, u.email, u.display_name, u.status AS account_status, "
            + "tu.status, tu.joined_at, u.last_login_at, "
            + "(SELECT i.expires_at FROM identity.invitations i WHERE i.user_id = u.user_id AND i.tenant_id = tu.tenant_id "
            + "AND i.status = 'PENDING') AS invitation_expires_at";

    private static final RowMapper<MemberRow> MEMBER_MAPPER = (rs, n) -> new MemberRow(
            Db.uuid(rs, "user_id"), rs.getString("email"), rs.getString("display_name"), rs.getString("account_status"),
            rs.getString("status"), Db.instant(rs, "joined_at"), Db.instant(rs, "last_login_at"),
            Db.instant(rs, "invitation_expires_at"));

    private static final String PLATFORM_FROM = " FROM identity.users u WHERE u.user_type = 'PLATFORM'"
            + " AND (CAST(:status AS text) IS NULL OR u.status = CAST(:status AS text))"
            + " AND (CAST(:q AS text) IS NULL OR u.email ILIKE CAST(:q AS text) OR u.display_name ILIKE CAST(:q AS text))";

    private static final String PLATFORM_SELECT = "SELECT u.user_id, u.email, u.display_name, u.status, u.last_login_at, "
            + "(SELECT i.expires_at FROM identity.invitations i WHERE i.user_id = u.user_id AND i.tenant_id IS NULL "
            + "AND i.status = 'PENDING') AS invitation_expires_at";

    private static final RowMapper<PlatformUserRow> PLATFORM_MAPPER = (rs, n) -> new PlatformUserRow(
            Db.uuid(rs, "user_id"), rs.getString("email"), rs.getString("display_name"), rs.getString("status"),
            Db.instant(rs, "last_login_at"), Db.instant(rs, "invitation_expires_at"));

    private final JdbcClient jdbc;

    public MembershipRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- tenant members ---------------------------------------------------------------------------------------

    public List<MemberRow> listMembers(UUID tenantId, String status, String pattern, int limit, int offset) {
        return jdbc.sql(MEMBER_SELECT + MEMBER_FROM + " ORDER BY lower(u.display_name), u.email LIMIT :limit OFFSET :offset")
                .param("tenant", tenantId).param("status", status).param("q", pattern)
                .param("limit", limit).param("offset", offset).query(MEMBER_MAPPER).list();
    }

    public long countMembers(UUID tenantId, String status, String pattern) {
        return jdbc.sql("SELECT count(*)" + MEMBER_FROM)
                .param("tenant", tenantId).param("status", status).param("q", pattern).query(Long.class).single();
    }

    public Optional<MemberRow> findMember(UUID tenantId, UUID userId) {
        return jdbc.sql(MEMBER_SELECT + " FROM identity.tenant_users tu JOIN identity.users u ON u.user_id = tu.user_id "
                        + "WHERE tu.tenant_id = :tenant AND tu.user_id = :user")
                .param("tenant", tenantId).param("user", userId).query(MEMBER_MAPPER).optional();
    }

    /** Role codes per user for one tenant. */
    public Map<UUID, List<String>> rolesByUser(UUID tenantId, Collection<UUID> userIds) {
        Map<UUID, List<String>> result = new HashMap<>();
        if (userIds.isEmpty()) {
            return result;
        }
        jdbc.sql("SELECT ur.user_id, r.code FROM identity.user_roles ur JOIN identity.roles r ON r.role_id = ur.role_id "
                        + "WHERE ur.tenant_id = :tenant AND ur.user_id IN (:ids) ORDER BY r.code")
                .param("tenant", tenantId).param("ids", userIds)
                .query((rs, n) -> Map.entry(Db.uuid(rs, "user_id"), rs.getString("code"))).list()
                .forEach(e -> result.computeIfAbsent(e.getKey(), k -> new java.util.ArrayList<>()).add(e.getValue()));
        return result;
    }

    /** The system roles a tenant can assign, with their permissions. */
    public List<RoleInfo> tenantRoles() {
        return jdbc.sql("SELECT r.code, r.name, r.description, "
                        + "COALESCE(array_agg(p.code ORDER BY p.code) FILTER (WHERE p.code IS NOT NULL), '{}') AS permissions "
                        + "FROM identity.roles r LEFT JOIN identity.role_permissions rp ON rp.role_id = r.role_id "
                        + "LEFT JOIN identity.permissions p ON p.permission_id = rp.permission_id "
                        + "WHERE r.scope = 'TENANT' AND r.tenant_id IS NULL "
                        + "GROUP BY r.role_id, r.code, r.name, r.description ORDER BY r.code")
                .query((rs, n) -> new RoleInfo(rs.getString("code"), rs.getString("name"), rs.getString("description"),
                        List.of((String[]) rs.getArray("permissions").getArray())))
                .list();
    }

    public void insertMembership(UUID tenantId, UUID userId, String status) {
        jdbc.sql("INSERT INTO identity.tenant_users (tenant_id, user_id, status) VALUES (:tenant, :user, :status)")
                .param("tenant", tenantId).param("user", userId).param("status", status).update();
    }

    public void setMembershipStatus(UUID tenantId, UUID userId, String status) {
        jdbc.sql("UPDATE identity.tenant_users SET status = :status WHERE tenant_id = :tenant AND user_id = :user")
                .param("status", status).param("tenant", tenantId).param("user", userId).update();
    }

    public void addRoles(UUID tenantId, UUID userId, Collection<String> roleCodes, UUID assignedBy) {
        for (String code : roleCodes) {
            jdbc.sql("INSERT INTO identity.user_roles (tenant_id, user_id, role_id, assigned_by) "
                            + "SELECT :tenant, :user, role_id, CAST(:by AS uuid) FROM identity.roles "
                            + "WHERE code = :code AND scope = 'TENANT' AND tenant_id IS NULL")
                    .param("tenant", tenantId).param("user", userId).param("code", code)
                    .param("by", assignedBy == null ? null : assignedBy.toString()).update();
        }
    }

    public void removeRoles(UUID tenantId, UUID userId, Collection<String> roleCodes) {
        if (roleCodes.isEmpty()) {
            return;
        }
        jdbc.sql("DELETE FROM identity.user_roles WHERE tenant_id = :tenant AND user_id = :user AND role_id IN "
                        + "(SELECT role_id FROM identity.roles WHERE code IN (:codes) AND scope = 'TENANT' AND tenant_id IS NULL)")
                .param("tenant", tenantId).param("user", userId).param("codes", roleCodes).update();
    }

    /** Owners whose membership and account are both ACTIVE, optionally not counting one user. */
    public long countActiveOwners(UUID tenantId, UUID excludedUser) {
        return jdbc.sql("SELECT count(*) FROM identity.tenant_users tu JOIN identity.users u ON u.user_id = tu.user_id "
                        + "JOIN identity.user_roles ur ON ur.tenant_id = tu.tenant_id AND ur.user_id = tu.user_id "
                        + "JOIN identity.roles r ON r.role_id = ur.role_id AND r.code = 'TENANT_OWNER' AND r.scope = 'TENANT' "
                        + "WHERE tu.tenant_id = :tenant AND tu.status = 'ACTIVE' AND u.status = 'ACTIVE' "
                        + "AND (CAST(:excluded AS uuid) IS NULL OR tu.user_id <> CAST(:excluded AS uuid))")
                .param("tenant", tenantId).param("excluded", excludedUser == null ? null : excludedUser.toString())
                .query(Long.class).single();
    }

    /** Serialises concurrent owner/role/status decisions for one tenant so "last owner" checks cannot race. */
    public void lockTenant(UUID tenantId) {
        jdbc.sql("SELECT tenant_id FROM platform.tenants WHERE tenant_id = :tenant FOR UPDATE")
                .param("tenant", tenantId).query().listOfRows();
    }

    /** A newly invited owner replaces earlier, never-accepted owner invitations of the same tenant. */
    public void supersedeInvitedOwners(UUID tenantId, UUID keepUserId, Instant now) {
        String invitedOwners = "SELECT tu.user_id FROM identity.tenant_users tu "
                + "JOIN identity.user_roles ur ON ur.tenant_id = tu.tenant_id AND ur.user_id = tu.user_id "
                + "JOIN identity.roles r ON r.role_id = ur.role_id AND r.code = 'TENANT_OWNER' AND r.scope = 'TENANT' "
                + "WHERE tu.tenant_id = :tenant AND tu.status = 'INVITED' AND tu.user_id <> :keep";
        jdbc.sql("UPDATE identity.invitations SET status = 'REVOKED', revoked_at = :now WHERE tenant_id = :tenant "
                        + "AND status = 'PENDING' AND user_id IN (" + invitedOwners + ")")
                .param("now", Db.ts(now)).param("tenant", tenantId).param("keep", keepUserId).update();
        jdbc.sql("UPDATE identity.tenant_users SET status = 'DEACTIVATED' WHERE tenant_id = :tenant AND user_id IN ("
                        + invitedOwners + ")")
                .param("tenant", tenantId).param("keep", keepUserId).update();
    }

    // ---- platform operators -----------------------------------------------------------------------------------

    public List<PlatformUserRow> listPlatformUsers(String status, String pattern, int limit, int offset) {
        return jdbc.sql(PLATFORM_SELECT + PLATFORM_FROM + " ORDER BY lower(u.display_name), u.email LIMIT :limit OFFSET :offset")
                .param("status", status).param("q", pattern).param("limit", limit).param("offset", offset)
                .query(PLATFORM_MAPPER).list();
    }

    public long countPlatformUsers(String status, String pattern) {
        return jdbc.sql("SELECT count(*)" + PLATFORM_FROM)
                .param("status", status).param("q", pattern).query(Long.class).single();
    }

    public Optional<PlatformUserRow> findPlatformUser(UUID userId) {
        return jdbc.sql(PLATFORM_SELECT + " FROM identity.users u WHERE u.user_type = 'PLATFORM' AND u.user_id = :id")
                .param("id", userId).query(PLATFORM_MAPPER).optional();
    }

    public Map<UUID, List<String>> platformRolesByUser(Collection<UUID> userIds) {
        Map<UUID, List<String>> result = new HashMap<>();
        if (userIds.isEmpty()) {
            return result;
        }
        jdbc.sql("SELECT pur.user_id, r.code FROM identity.platform_user_roles pur JOIN identity.roles r "
                        + "ON r.role_id = pur.role_id WHERE pur.user_id IN (:ids) ORDER BY r.code")
                .param("ids", userIds)
                .query((rs, n) -> Map.entry(Db.uuid(rs, "user_id"), rs.getString("code"))).list()
                .forEach(e -> result.computeIfAbsent(e.getKey(), k -> new java.util.ArrayList<>()).add(e.getValue()));
        return result;
    }

    public long countActivePlatformAdmins(UUID excludedUser) {
        return jdbc.sql("SELECT count(*) FROM identity.users u JOIN identity.platform_user_roles pur ON pur.user_id = u.user_id "
                        + "JOIN identity.roles r ON r.role_id = pur.role_id AND r.code = 'PLATFORM_ADMIN' "
                        + "WHERE u.user_type = 'PLATFORM' AND u.status = 'ACTIVE' "
                        + "AND (CAST(:excluded AS uuid) IS NULL OR u.user_id <> CAST(:excluded AS uuid))")
                .param("excluded", excludedUser == null ? null : excludedUser.toString()).query(Long.class).single();
    }

    /** Serialises concurrent platform-operator changes so "last administrator" checks cannot race. */
    public void lockPlatformUsers() {
        jdbc.sql("SELECT user_id FROM identity.users WHERE user_type = 'PLATFORM' ORDER BY user_id FOR UPDATE")
                .query().listOfRows();
    }
}
