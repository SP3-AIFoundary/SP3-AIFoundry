package com.sp3.foundry.platform.identity.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/** Request and response shapes of the authentication API. None of them ever carries a password hash or a stored token. */
public final class AuthDtos {

    private AuthDtos() {}

    public record LoginRequest(
            @NotBlank @Size(max = 320) String email,
            @NotBlank @Size(max = 256) String password,
            /** Only needed when the user belongs to several tenants. Verified against membership, never trusted. */
            UUID tenantId) {}

    public record ChangePasswordRequest(
            @NotBlank @Size(max = 256) String currentPassword,
            @NotBlank @Size(max = 256) String newPassword) {}

    public record AcceptInvitationRequest(
            @NotBlank @Size(max = 200) String token,
            @NotBlank @Size(max = 256) String password) {}

    public record MeResponse(
            UUID userId,
            String email,
            String displayName,
            String userType,
            UUID tenantId,
            boolean mustChangePassword,
            List<String> roles,
            List<String> permissions) {

        static MeResponse from(AccessContext c) {
            return new MeResponse(c.userId(), c.email(), c.displayName(), c.userType(), c.tenantId(),
                    c.mustChangePassword(), c.roles(), c.permissions());
        }
    }

    public record LoginResponse(String accessToken, String tokenType, long expiresIn, boolean mustChangePassword,
                                MeResponse user) {}
}
