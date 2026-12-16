package com.sp3.foundry.platform.identity.admin;

import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.admin.AdminDtos.InvitationInfo;
import com.sp3.foundry.platform.identity.admin.AdminDtos.InvitedMemberResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.InvitedPlatformUserResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.MemberResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.PlatformUserResponse;
import com.sp3.foundry.platform.identity.data.AccessRepository;
import com.sp3.foundry.platform.identity.data.InvitationRepository;
import com.sp3.foundry.platform.identity.data.MembershipRepository;
import com.sp3.foundry.platform.identity.data.MembershipRepository.MemberRow;
import com.sp3.foundry.platform.identity.data.MembershipRepository.PlatformUserRow;
import com.sp3.foundry.platform.identity.data.RefreshTokenRepository;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.identity.data.UserRepository;
import com.sp3.foundry.platform.identity.data.UserRow;
import com.sp3.foundry.platform.identity.invitation.InvitationSender.DeliveryStatus;
import com.sp3.foundry.platform.identity.invitation.InvitationService;
import com.sp3.foundry.platform.identity.invitation.InvitationService.Issued;
import com.sp3.foundry.platform.tenant.Tenant;
import com.sp3.foundry.platform.tenant.TenantService;
import com.sp3.foundry.platform.tenant.TenantStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Platform-administrator side of identity management (EPIC-02 slice 3b): inviting a tenant's initial owner, reading a
 * tenant's users, and managing SP3 operators. Every method re-verifies in the database that the caller is an active
 * platform operator holding the required permission.
 */
@Service
public class PlatformAdminService {

    private static final Logger log = LoggerFactory.getLogger(PlatformAdminService.class);
    private static final String PLATFORM_ADMIN = "PLATFORM_ADMIN";

    private final MembershipRepository members;
    private final UserRepository users;
    private final AccessRepository access;
    private final InvitationRepository invitationRows;
    private final RefreshTokenRepository refreshTokens;
    private final InvitationService invitations;
    private final TenantService tenants;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    public PlatformAdminService(MembershipRepository members, UserRepository users, AccessRepository access,
                                InvitationRepository invitationRows, RefreshTokenRepository refreshTokens,
                                InvitationService invitations, TenantService tenants, RlsContext rls,
                                AuditRecorder audit, Clock clock, PlatformTransactionManager transactionManager) {
        this.members = members;
        this.users = users;
        this.access = access;
        this.invitationRows = invitationRows;
        this.refreshTokens = refreshTokens;
        this.invitations = invitations;
        this.tenants = tenants;
        this.rls = rls;
        this.audit = audit;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    // ---- a tenant's users (read only) ---------------------------------------------------------------------------------

    public PageResponse<MemberResponse> listTenantUsers(UUID callerId, UUID tenantId, String status, String q,
                                                        int page, int size) {
        AdminSupport.checkPaging(page, size);
        String statusFilter = AdminSupport.statusFilter(status);
        String pattern = AdminSupport.searchPattern(q);
        return readTx.execute(s -> {
            requirePlatformCaller(callerId, IdentityPermissions.PLATFORM_TENANT_USER_READ);
            rls.apply(tenantId, callerId, true);
            tenants.get(tenantId); // 404 TENANT_NOT_FOUND
            List<MemberRow> rows = members.listMembers(tenantId, statusFilter, pattern, size, page * size);
            long total = members.countMembers(tenantId, statusFilter, pattern);
            Map<UUID, List<String>> roles = members.rolesByUser(tenantId, rows.stream().map(MemberRow::userId).toList());
            List<MemberResponse> items = new ArrayList<>();
            for (MemberRow r : rows) {
                items.add(member(r, roles.getOrDefault(r.userId(), List.of())));
            }
            return new PageResponse<>(items, page, size, total, AdminSupport.totalPages(total, size));
        });
    }

    // ---- initial owner ---------------------------------------------------------------------------------------------------

    /**
     * Invites the tenant's owner at the tenant's registered owner contact e-mail (no other address can be supplied).
     * Sending again replaces the earlier link. Refused once an owner is active.
     */
    public InvitedMemberResponse inviteTenantOwner(UUID callerId, UUID tenantId, String displayName) {
        String name = AdminSupport.cleanName(displayName);
        record Created(MemberResponse member, Issued issued, String email) {}
        Created created;
        try {
            created = tx.execute(s -> {
                requirePlatformCaller(callerId, IdentityPermissions.PLATFORM_TENANT_MANAGE);
                rls.apply(tenantId, callerId, true);
                Tenant tenant = tenants.get(tenantId);
                if (tenant.getStatus() != TenantStatus.PENDING && tenant.getStatus() != TenantStatus.ACTIVE) {
                    throw ApiException.conflict("TENANT_NOT_INVITABLE",
                            "An owner can only be invited while the tenant is PENDING or ACTIVE.");
                }
                members.lockTenant(tenantId);
                if (members.countActiveOwners(tenantId, null) > 0) {
                    throw ApiException.conflict("OWNER_ALREADY_ACTIVE", "This tenant already has an active owner.");
                }
                String email = tenant.getOwnerContactEmail();
                UserRow existing = users.findByEmail(email).orElse(null);
                UUID userId;
                if (existing == null) {
                    userId = users.insertInvited(email, name, "TENANT", callerId);
                    members.insertMembership(tenantId, userId, "INVITED");
                    members.addRoles(tenantId, userId, Set.of(TenantUserService.OWNER), callerId);
                } else {
                    userId = existing.id();
                    MemberRow membership = members.findMember(tenantId, userId).orElse(null);
                    boolean reusable = !existing.isPlatform() && "INVITED".equals(existing.status()) && membership != null
                            && ("INVITED".equals(membership.status()) || "DEACTIVATED".equals(membership.status()));
                    if (!reusable) {
                        throw ApiException.conflict("USER_ALREADY_EXISTS",
                                "A user with the owner contact e-mail address already exists.");
                    }
                    if ("DEACTIVATED".equals(membership.status())) {
                        members.setMembershipStatus(tenantId, userId, "INVITED");
                    }
                    if (!access.tenantRoleCodes(tenantId, userId).contains(TenantUserService.OWNER)) {
                        members.addRoles(tenantId, userId, Set.of(TenantUserService.OWNER), callerId);
                    }
                }
                members.supersedeInvitedOwners(tenantId, userId, clock.instant());
                Issued issued = invitations.issue(userId, tenantId, callerId);
                audit.record(new AuditEvent(tenantId, callerId, "OWNER_INVITED", "USER", userId.toString(),
                        AuditOutcome.SUCCESS, Map.of()));
                MemberRow row = members.findMember(tenantId, userId).orElseThrow();
                return new Created(member(row, List.of(TenantUserService.OWNER)), issued, email);
            });
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("USER_ALREADY_EXISTS", "A user with the owner contact e-mail address already exists.");
        }
        DeliveryStatus delivery = invitations.deliver(created.issued(), created.email(), name);
        log.info("Owner invited tenantId={} userId={} delivery={}", tenantId, created.member().userId(), delivery);
        return new InvitedMemberResponse(created.member(),
                new InvitationInfo(created.issued().expiresAt(), delivery.name()));
    }

    // ---- platform operators ---------------------------------------------------------------------------------------------

    public PageResponse<PlatformUserResponse> listPlatformUsers(UUID callerId, String status, String q, int page, int size) {
        AdminSupport.checkPaging(page, size);
        String statusFilter = AdminSupport.statusFilter(status);
        String pattern = AdminSupport.searchPattern(q);
        return readTx.execute(s -> {
            requirePlatformCaller(callerId, IdentityPermissions.PLATFORM_USER_READ, IdentityPermissions.PLATFORM_USER_MANAGE);
            List<PlatformUserRow> rows = members.listPlatformUsers(statusFilter, pattern, size, page * size);
            long total = members.countPlatformUsers(statusFilter, pattern);
            Map<UUID, List<String>> roles = members.platformRolesByUser(rows.stream().map(PlatformUserRow::userId).toList());
            List<PlatformUserResponse> items = new ArrayList<>();
            for (PlatformUserRow r : rows) {
                items.add(operator(r, roles.getOrDefault(r.userId(), List.of())));
            }
            return new PageResponse<>(items, page, size, total, AdminSupport.totalPages(total, size));
        });
    }

    public InvitedPlatformUserResponse invitePlatformUser(UUID callerId, String email, String displayName) {
        String normalised = AdminSupport.normaliseEmail(email);
        String name = AdminSupport.cleanName(displayName);
        record Created(PlatformUserResponse user, Issued issued) {}
        Created created;
        try {
            created = tx.execute(s -> {
                requirePlatformCaller(callerId, IdentityPermissions.PLATFORM_USER_MANAGE);
                rls.apply(null, callerId, true);
                members.lockPlatformUsers();
                if (users.findByEmail(normalised).isPresent()) {
                    throw ApiException.conflict("USER_ALREADY_EXISTS", "A user with this e-mail address already exists.");
                }
                UUID userId = users.insertInvited(normalised, name, "PLATFORM", callerId);
                access.assignPlatformRole(userId, PLATFORM_ADMIN, callerId);
                Issued issued = invitations.issue(userId, null, callerId);
                audit.record(new AuditEvent(null, callerId, "PLATFORM_USER_INVITED", "USER", userId.toString(),
                        AuditOutcome.SUCCESS, Map.of("roles", List.of(PLATFORM_ADMIN))));
                return new Created(operatorOf(userId), issued);
            });
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("USER_ALREADY_EXISTS", "A user with this e-mail address already exists.");
        }
        DeliveryStatus delivery = invitations.deliver(created.issued(), normalised, name);
        return new InvitedPlatformUserResponse(created.user(), new InvitationInfo(created.issued().expiresAt(), delivery.name()));
    }

    public InvitedPlatformUserResponse reinvitePlatformUser(UUID callerId, UUID userId) {
        record Reissued(PlatformUserResponse user, Issued issued, String email, String name) {}
        Reissued result = tx.execute(s -> {
            requirePlatformCaller(callerId, IdentityPermissions.PLATFORM_USER_MANAGE);
            rls.apply(null, callerId, true);
            members.lockPlatformUsers();
            UserRow account = requirePlatformUser(userId);
            boolean neverAccepted = account.passwordHash() == null
                    && ("INVITED".equals(account.status()) || "DEACTIVATED".equals(account.status()));
            if (!neverAccepted) {
                throw ApiException.conflict("INVITATION_NOT_APPLICABLE",
                        "A new invitation can only be sent to a user who has not accepted the first one.");
            }
            if ("DEACTIVATED".equals(account.status())) {
                users.setStatus(userId, "INVITED", callerId);
            }
            Issued issued = invitations.issue(userId, null, callerId);
            audit.record(new AuditEvent(null, callerId, "INVITATION_RESENT", "USER", userId.toString(),
                    AuditOutcome.SUCCESS, Map.of()));
            return new Reissued(operatorOf(userId), issued, account.email(), account.displayName());
        });
        DeliveryStatus delivery = invitations.deliver(result.issued(), result.email(), result.name());
        return new InvitedPlatformUserResponse(result.user(), new InvitationInfo(result.issued().expiresAt(), delivery.name()));
    }

    public PlatformUserResponse setPlatformUserStatus(UUID callerId, UUID userId, String target) {
        if (!"ACTIVE".equals(target) && !"DEACTIVATED".equals(target)) {
            throw ApiException.validation("status", "Must be ACTIVE or DEACTIVATED.");
        }
        return tx.execute(s -> {
            requirePlatformCaller(callerId, IdentityPermissions.PLATFORM_USER_MANAGE);
            rls.apply(null, callerId, true);
            members.lockPlatformUsers();
            UserRow account = requirePlatformUser(userId);
            if (userId.equals(callerId)) {
                throw ApiException.conflict("CANNOT_CHANGE_OWN_STATUS", "You cannot change your own status.");
            }
            if (target.equals(account.status())) {
                return operatorOf(userId);
            }
            Instant now = clock.instant();
            if ("DEACTIVATED".equals(target)) {
                if (account.isActive() && access.platformRoleCodes(userId).contains(PLATFORM_ADMIN)
                        && members.countActivePlatformAdmins(userId) == 0) {
                    throw ApiException.conflict("LAST_PLATFORM_ADMIN", "At least one active platform administrator is required.");
                }
                users.setStatus(userId, "DEACTIVATED", callerId);
                invitationRows.revokePending(userId, null, now);
                refreshTokens.revokeAllForUser(userId, now, "ACCOUNT_DEACTIVATED");
                audit.record(new AuditEvent(null, callerId, "PLATFORM_USER_DEACTIVATED", "USER", userId.toString(),
                        AuditOutcome.SUCCESS, Map.of("previousStatus", account.status())));
            } else {
                if (account.passwordHash() == null) {
                    throw ApiException.conflict("USER_NOT_ACCEPTED",
                            "This user has not accepted an invitation yet. Send a new invitation instead.");
                }
                users.setStatus(userId, "ACTIVE", callerId);
                audit.record(new AuditEvent(null, callerId, "PLATFORM_USER_REACTIVATED", "USER", userId.toString(),
                        AuditOutcome.SUCCESS, Map.of()));
            }
            return operatorOf(userId);
        });
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------------

    private void requirePlatformCaller(UUID callerId, String... anyOf) {
        UserRow caller = users.findById(callerId).orElse(null);
        if (caller == null || !caller.isActive() || !caller.isPlatform() || caller.mustChangePassword()) {
            throw ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action.");
        }
        List<String> held = access.platformPermissionCodes(callerId);
        for (String permission : anyOf) {
            if (held.contains(permission)) {
                return;
            }
        }
        throw ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action.");
    }

    private UserRow requirePlatformUser(UUID userId) {
        UserRow account = users.findByIdForUpdate(userId).orElse(null);
        if (account == null || !account.isPlatform()) {
            throw ApiException.notFound("USER_NOT_FOUND", "The user was not found.");
        }
        return account;
    }

    private PlatformUserResponse operatorOf(UUID userId) {
        PlatformUserRow row = members.findPlatformUser(userId)
                .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "The user was not found."));
        return operator(row, members.platformRolesByUser(List.of(userId)).getOrDefault(userId, List.of()));
    }

    private static PlatformUserResponse operator(PlatformUserRow r, List<String> roles) {
        return new PlatformUserResponse(r.userId(), r.email(), r.displayName(), r.status(), roles, r.lastLoginAt(),
                r.invitationExpiresAt());
    }

    private static MemberResponse member(MemberRow r, List<String> roles) {
        return new MemberResponse(r.userId(), r.email(), r.displayName(), r.status(), r.accountStatus(), roles,
                r.joinedAt(), r.lastLoginAt(), r.invitationExpiresAt());
    }
}
