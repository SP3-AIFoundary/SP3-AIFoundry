package com.sp3.foundry.platform.aimodel;

import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.identity.data.AccessRepository;
import com.sp3.foundry.platform.identity.data.UserRepository;
import com.sp3.foundry.platform.identity.data.UserRow;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Re-checks in the database, inside the service transaction, that the caller is still an active platform operator who
 * holds one of the needed permissions. The method-security annotation on the controller is the first gate; this is the
 * second, so a token that was valid a moment ago cannot act after its holder lost access.
 */
@Component
class PlatformCallerGuard {

    private final UserRepository users;
    private final AccessRepository access;

    PlatformCallerGuard(UserRepository users, AccessRepository access) {
        this.users = users;
        this.access = access;
    }

    void require(UUID callerId, String... anyOf) {
        UserRow caller = users.findById(callerId).orElse(null);
        if (caller == null || !caller.isActive() || !caller.isPlatform() || caller.mustChangePassword()) {
            throw denied();
        }
        List<String> held = access.platformPermissionCodes(callerId);
        for (String permission : anyOf) {
            if (held.contains(permission)) {
                return;
            }
        }
        throw denied();
    }

    private static ApiException denied() {
        return ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action.");
    }
}
