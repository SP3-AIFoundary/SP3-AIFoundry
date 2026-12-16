package com.sp3.foundry.platform.identity.admin;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request and response shapes of the user and role management APIs. No response carries a credential or a token. */
public final class AdminDtos {

    private AdminDtos() {}

    public record InviteUserRequest(
            @NotBlank @Email @Size(max = 320) String email,
            @NotBlank @Size(max = 200) String displayName,
            @NotEmpty @Size(max = 10) List<@NotBlank @Size(max = 50) String> roles) {}

    public record SetRolesRequest(@NotEmpty @Size(max = 10) List<@NotBlank @Size(max = 50) String> roles) {}

    public record SetStatusRequest(@NotNull @Pattern(regexp = "ACTIVE|DEACTIVATED") String status) {}

    public record InvitePlatformUserRequest(
            @NotBlank @Email @Size(max = 320) String email,
            @NotBlank @Size(max = 200) String displayName) {}

    public record OwnerInvitationRequest(@NotBlank @Size(max = 200) String displayName) {}

    /** {@code status} is the membership status in the tenant; {@code accountStatus} is the account's own status. */
    public record MemberResponse(
            UUID userId,
            String email,
            String displayName,
            String status,
            String accountStatus,
            List<String> roles,
            Instant joinedAt,
            Instant lastLoginAt,
            Instant invitationExpiresAt) {}

    public record PlatformUserResponse(
            UUID userId,
            String email,
            String displayName,
            String status,
            List<String> roles,
            Instant lastLoginAt,
            Instant invitationExpiresAt) {}

    /** The link itself is never returned; {@code deliveryStatus} says honestly whether anything was delivered. */
    public record InvitationInfo(Instant expiresAt, String deliveryStatus) {}

    public record InvitedMemberResponse(MemberResponse user, InvitationInfo invitation) {}

    public record InvitedPlatformUserResponse(PlatformUserResponse user, InvitationInfo invitation) {}

    public record RoleResponse(String code, String name, String description, List<String> permissions) {}
}
