package com.sp3.foundry.platform.identity.admin;

import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.InvitePlatformUserRequest;
import com.sp3.foundry.platform.identity.admin.AdminDtos.InvitedMemberResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.InvitedPlatformUserResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.MemberResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.OwnerInvitationRequest;
import com.sp3.foundry.platform.identity.admin.AdminDtos.PlatformUserResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.SetStatusRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Platform-administrator identity management (EPIC-02): tenant owners, a tenant's users, and SP3 operators. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Platform identity", description = "Owner invitations, tenant user listing and platform operator management (EPIC-02)")
@SecurityRequirement(name = "bearerAuth")
public class PlatformAdminController {

    private final PlatformAdminService service;
    private final CallerContext caller;

    public PlatformAdminController(PlatformAdminService service, CallerContext caller) {
        this.service = service;
        this.caller = caller;
    }

    @PostMapping("/tenants/{tenantId}/owner-invitation")
    @PreAuthorize(IdentityPermissions.CAN_MANAGE_TENANTS)
    @Operation(summary = "Invite (or re-invite) the tenant's initial owner",
            description = "The invitation goes to the tenant's registered owner contact e-mail. The tenant becomes ACTIVE when the "
                    + "owner accepts. 409 OWNER_ALREADY_ACTIVE once an owner is active, 409 TENANT_NOT_INVITABLE for suspended or closed tenants.")
    public InvitedMemberResponse inviteOwner(@PathVariable UUID tenantId, @Valid @RequestBody OwnerInvitationRequest request) {
        return service.inviteTenantOwner(caller.userId(), tenantId, request.displayName());
    }

    @GetMapping("/tenants/{tenantId}/users")
    @PreAuthorize(IdentityPermissions.CAN_READ_PLATFORM_TENANT_USERS)
    @Operation(summary = "List the users of a tenant (read only)")
    public PageResponse<MemberResponse> tenantUsers(
            @PathVariable UUID tenantId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.listTenantUsers(caller.userId(), tenantId, status, q, page, size);
    }

    @GetMapping("/platform/users")
    @PreAuthorize(IdentityPermissions.CAN_READ_PLATFORM_USERS)
    @Operation(summary = "List SP3 platform operators")
    public PageResponse<PlatformUserResponse> platformUsers(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.listPlatformUsers(caller.userId(), status, q, page, size);
    }

    @PostMapping("/platform/users")
    @PreAuthorize(IdentityPermissions.CAN_MANAGE_PLATFORM_USERS)
    @Operation(summary = "Invite a new platform administrator")
    public ResponseEntity<InvitedPlatformUserResponse> invitePlatformUser(@Valid @RequestBody InvitePlatformUserRequest request) {
        InvitedPlatformUserResponse body = service.invitePlatformUser(caller.userId(), request.email(), request.displayName());
        return ResponseEntity.created(URI.create("/api/v1/platform/users/" + body.user().userId())).body(body);
    }

    @PatchMapping("/platform/users/{userId}")
    @PreAuthorize(IdentityPermissions.CAN_MANAGE_PLATFORM_USERS)
    @Operation(summary = "Deactivate or reactivate a platform operator",
            description = "You cannot change yourself and the last active platform administrator cannot be deactivated.")
    public PlatformUserResponse setPlatformUserStatus(@PathVariable UUID userId, @Valid @RequestBody SetStatusRequest request) {
        return service.setPlatformUserStatus(caller.userId(), userId, request.status());
    }

    @PostMapping("/platform/users/{userId}/invitation")
    @PreAuthorize(IdentityPermissions.CAN_MANAGE_PLATFORM_USERS)
    @Operation(summary = "Send a new invitation to a platform operator who has not accepted yet")
    public InvitedPlatformUserResponse reinvitePlatformUser(@PathVariable UUID userId) {
        return service.reinvitePlatformUser(caller.userId(), userId);
    }
}
