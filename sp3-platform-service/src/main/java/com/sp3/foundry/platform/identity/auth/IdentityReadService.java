package com.sp3.foundry.platform.identity.auth;

import com.sp3.foundry.platform.identity.data.AccessRepository;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.identity.data.UserRepository;
import com.sp3.foundry.platform.identity.data.UserRow;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Loads a user's current state and permissions from the database on every request, so deactivation, role changes and
 * tenant suspension take effect immediately (decision A-02). Fails closed: anything unexpected yields "no access".
 */
@Service
public class IdentityReadService {

    private final UserRepository users;
    private final AccessRepository access;
    private final RlsContext rls;

    public IdentityReadService(UserRepository users, AccessRepository access, RlsContext rls) {
        this.users = users;
        this.access = access;
        this.rls = rls;
    }

    /**
     * @param tenantId the active tenant claimed by the token (null for platform operators)
     * @return empty when the user or tenant context is no longer valid
     */
    @Transactional(readOnly = true)
    public Optional<AccessContext> load(UUID userId, UUID tenantId) {
        UserRow user = users.findById(userId).orElse(null);
        if (user == null || !user.isActive()) {
            return Optional.empty();
        }
        if (user.isPlatform()) {
            if (tenantId != null) {
                return Optional.empty(); // platform operators never act inside a tenant
            }
            List<String> roles = access.platformRoleCodes(userId);
            List<String> permissions = access.platformPermissionCodes(userId);
            return Optional.of(context(user, null, roles, permissions));
        }
        if (tenantId == null) {
            return Optional.empty(); // tenant users always act inside exactly one tenant
        }
        rls.apply(tenantId, userId, false);
        if (!access.isActiveMemberOfActiveTenant(userId, tenantId)) {
            return Optional.empty();
        }
        return Optional.of(context(user, tenantId, access.tenantRoleCodes(tenantId, userId),
                access.tenantPermissionCodes(tenantId, userId)));
    }

    private static AccessContext context(UserRow user, UUID tenantId, List<String> roles, List<String> permissions) {
        // A user who must change the password holds no permissions until they do.
        List<String> effective = user.mustChangePassword() ? List.of() : permissions;
        return new AccessContext(user.id(), user.email(), user.displayName(), user.userType(), tenantId,
                user.mustChangePassword(), roles, effective);
    }
}
