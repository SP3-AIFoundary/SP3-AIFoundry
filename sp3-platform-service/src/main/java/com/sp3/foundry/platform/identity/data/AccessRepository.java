package com.sp3.foundry.platform.identity.data;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Memberships, roles and permissions. Tenant-scoped reads rely on the row-level-security context set by
 * {@link RlsContext}; the queries ALSO filter by tenant explicitly (defence in depth, never RLS alone).
 */
@Repository
public class AccessRepository {

    /** A tenant the user can currently act in (membership ACTIVE and tenant ACTIVE). */
    public record TenantAccess(UUID tenantId, String slug, String name) {}

    private final JdbcClient jdbc;

    public AccessRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<TenantAccess> activeTenants(UUID userId) {
        return jdbc.sql("SELECT t.tenant_id, t.slug, t.name FROM identity.tenant_users tu "
                        + "JOIN platform.tenants t ON t.tenant_id = tu.tenant_id "
                        + "WHERE tu.user_id = :user AND tu.status = 'ACTIVE' AND t.status = 'ACTIVE' ORDER BY t.name")
                .param("user", userId)
                .query((rs, n) -> new TenantAccess(Db.uuid(rs, "tenant_id"), rs.getString("slug"), rs.getString("name")))
                .list();
    }

    public boolean isActiveMemberOfActiveTenant(UUID userId, UUID tenantId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM identity.tenant_users tu JOIN platform.tenants t "
                        + "ON t.tenant_id = tu.tenant_id WHERE tu.user_id = :user AND tu.tenant_id = :tenant "
                        + "AND tu.status = 'ACTIVE' AND t.status = 'ACTIVE')")
                .param("user", userId).param("tenant", tenantId).query(Boolean.class).single();
    }

    public List<String> platformRoleCodes(UUID userId) {
        return jdbc.sql("SELECT r.code FROM identity.platform_user_roles pur JOIN identity.roles r ON r.role_id = pur.role_id "
                        + "WHERE pur.user_id = :user ORDER BY r.code")
                .param("user", userId).query(String.class).list();
    }

    public List<String> platformPermissionCodes(UUID userId) {
        return jdbc.sql("SELECT DISTINCT p.code FROM identity.platform_user_roles pur "
                        + "JOIN identity.role_permissions rp ON rp.role_id = pur.role_id "
                        + "JOIN identity.permissions p ON p.permission_id = rp.permission_id "
                        + "WHERE pur.user_id = :user ORDER BY p.code")
                .param("user", userId).query(String.class).list();
    }

    public List<String> tenantRoleCodes(UUID tenantId, UUID userId) {
        return jdbc.sql("SELECT r.code FROM identity.user_roles ur JOIN identity.roles r ON r.role_id = ur.role_id "
                        + "WHERE ur.tenant_id = :tenant AND ur.user_id = :user ORDER BY r.code")
                .param("tenant", tenantId).param("user", userId).query(String.class).list();
    }

    public List<String> tenantPermissionCodes(UUID tenantId, UUID userId) {
        return jdbc.sql("SELECT DISTINCT p.code FROM identity.user_roles ur "
                        + "JOIN identity.role_permissions rp ON rp.role_id = ur.role_id "
                        + "JOIN identity.permissions p ON p.permission_id = rp.permission_id "
                        + "WHERE ur.tenant_id = :tenant AND ur.user_id = :user ORDER BY p.code")
                .param("tenant", tenantId).param("user", userId).query(String.class).list();
    }

    public void assignPlatformRole(UUID userId, String roleCode, UUID assignedBy) {
        jdbc.sql("INSERT INTO identity.platform_user_roles (user_id, role_id, assigned_by) "
                        + "SELECT :user, role_id, CAST(:by AS uuid) FROM identity.roles WHERE code = :code AND scope = 'PLATFORM' "
                        + "AND tenant_id IS NULL")
                .param("user", userId).param("code", roleCode).param("by", assignedBy == null ? null : assignedBy.toString())
                .update();
    }

    public void activateMembership(UUID tenantId, UUID userId) {
        jdbc.sql("UPDATE identity.tenant_users SET status = 'ACTIVE' WHERE tenant_id = :tenant AND user_id = :user "
                        + "AND status = 'INVITED'")
                .param("tenant", tenantId).param("user", userId).update();
    }
}
