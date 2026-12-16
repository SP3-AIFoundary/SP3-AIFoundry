package com.sp3.foundry.platform.identity.admin;

import com.sp3.foundry.platform.common.api.ApiError;
import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.InviteUserRequest;
import com.sp3.foundry.platform.identity.admin.AdminDtos.InvitedMemberResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.MemberResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.RoleResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.SetRolesRequest;
import com.sp3.foundry.platform.identity.admin.AdminDtos.SetStatusRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Users, roles and invitations of the caller's own tenant (EPIC-02). There is deliberately no tenant parameter: the
 * tenant is the one in the verified token, so a caller cannot address another tenant by any request value.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Tenant users and roles", description = "Manage the members, roles and invitations of the signed-in user's tenant (EPIC-02)")
@SecurityRequirement(name = "bearerAuth")
public class TenantUserController {

    private final TenantUserService service;
    private final CallerContext caller;

    public TenantUserController(TenantUserService service, CallerContext caller) {
        this.service = service;
        this.caller = caller;
    }

    @GetMapping("/users")
    @PreAuthorize(IdentityPermissions.CAN_READ_TENANT_USERS)
    @Operation(summary = "List the members of the own tenant",
            description = "Filters: status (ACTIVE, INVITED, DEACTIVATED) and q (e-mail or name contains). Sorted by name. Page size 1..100.")
    public PageResponse<MemberResponse> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.list(caller.userId(), caller.requireTenantId(), status, q, page, size);
    }

    @GetMapping("/users/{userId}")
    @PreAuthorize(IdentityPermissions.CAN_READ_TENANT_USERS)
    @Operation(summary = "Get one member of the own tenant",
            description = "404 USER_NOT_FOUND for unknown users and for users of other tenants alike.")
    public MemberResponse get(@PathVariable UUID userId) {
        return service.get(caller.userId(), caller.requireTenantId(), userId);
    }

    @PostMapping("/users")
    @PreAuthorize(IdentityPermissions.CAN_MANAGE_TENANT_USERS)
    @Operation(summary = "Invite a new user into the own tenant",
            description = "Creates the account in INVITED state with the given roles. The invitation link is delivered through the "
                    + "configured sender and is never returned. 409 USER_ALREADY_EXISTS if the e-mail is already registered. "
                    + "Granting TENANT_OWNER requires the caller to be an owner.")
    @ApiResponse(responseCode = "409", description = "E-mail already registered", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<InvitedMemberResponse> invite(@Valid @RequestBody InviteUserRequest request) {
        InvitedMemberResponse body = service.invite(caller.userId(), caller.requireTenantId(), request.email(),
                request.displayName(), request.roles());
        return ResponseEntity.created(URI.create("/api/v1/users/" + body.user().userId())).body(body);
    }

    @PatchMapping("/users/{userId}")
    @PreAuthorize(IdentityPermissions.CAN_MANAGE_TENANT_USERS)
    @Operation(summary = "Deactivate or reactivate a member",
            description = "Deactivation ends the member's sessions immediately and revokes an open invitation. You cannot change "
                    + "yourself, only an owner can change an owner, and the last active owner cannot be deactivated.")
    public MemberResponse setStatus(@PathVariable UUID userId, @Valid @RequestBody SetStatusRequest request) {
        return service.setStatus(caller.userId(), caller.requireTenantId(), userId, request.status());
    }

    @PutMapping("/users/{userId}/roles")
    @PreAuthorize(IdentityPermissions.CAN_MANAGE_TENANT_USERS)
    @Operation(summary = "Replace a member's roles",
            description = "The given list becomes the member's complete role set (at least one). Only an owner can grant or remove "
                    + "TENANT_OWNER; nobody can change their own roles.")
    public MemberResponse setRoles(@PathVariable UUID userId, @Valid @RequestBody SetRolesRequest request) {
        return service.setRoles(caller.userId(), caller.requireTenantId(), userId, request.roles());
    }

    @PostMapping("/users/{userId}/invitation")
    @PreAuthorize(IdentityPermissions.CAN_MANAGE_TENANT_USERS)
    @Operation(summary = "Send a new invitation to a member who has not accepted yet",
            description = "Replaces the earlier link. 409 INVITATION_NOT_APPLICABLE for members who already accepted.")
    public InvitedMemberResponse reinvite(@PathVariable UUID userId) {
        return service.reinvite(caller.userId(), caller.requireTenantId(), userId);
    }

    @GetMapping("/roles")
    @PreAuthorize(IdentityPermissions.CAN_READ_TENANT_ROLES)
    @Operation(summary = "List the roles a tenant can assign, with their permissions")
    public List<RoleResponse> roles() {
        return service.roles();
    }
}
