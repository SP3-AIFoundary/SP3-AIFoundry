package com.sp3.foundry.platform.identity.data;

import java.time.Instant;
import java.util.UUID;

/** A row of identity.users. The password hash stays inside the identity module. */
public record UserRow(
        UUID id,
        String email,
        String displayName,
        String userType,
        String status,
        String passwordHash,
        boolean mustChangePassword,
        int failedLoginCount,
        Instant lockedUntil) {

    public boolean isPlatform() {
        return "PLATFORM".equals(userType);
    }

    public boolean isActive() {
        return "ACTIVE".equals(status);
    }
}
