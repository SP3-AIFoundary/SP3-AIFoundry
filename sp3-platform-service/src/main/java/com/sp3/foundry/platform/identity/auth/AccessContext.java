package com.sp3.foundry.platform.identity.auth;

import java.util.List;
import java.util.UUID;

/** The verified, freshly loaded identity behind a request: who, in which tenant, with which roles and permissions. */
public record AccessContext(
        UUID userId,
        String email,
        String displayName,
        String userType,
        UUID tenantId,
        boolean mustChangePassword,
        List<String> roles,
        List<String> permissions) {}
