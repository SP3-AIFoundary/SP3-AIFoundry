package com.sp3.foundry.platform.identity.admin;

import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.admin.AdminDtos.InvitationInfo;
import com.sp3.foundry.platform.identity.admin.AdminDtos.InvitedMemberResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.MemberResponse;
import com.sp3.foundry.platform.identity.admin.AdminDtos.RoleResponse;
import com.sp3.foundry.platform.identity.data.AccessRepository;
import com.sp3.foundry.platform.identity.data.MembershipRepository;
import com.sp3.foundry.platform.identity.data.MembershipRepository.MemberRow;
import com.sp3.foundry.platform.identity.data.RefreshTokenRepository;
import com.sp3.foundry.platform.identity.data.InvitationRepository;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.subscription.QuotaService;
import com.sp3.foundry.platform.identity.data.UserRepository;
import com.sp3.foundry.platform.identity.data.UserRow;
import com.sp3.foundry.platform.identity.invitation.InvitationService;
import com.sp3.foundry.platform.identity.invitation.InvitationService.Issued;
import com.sp3.foundry.platform.identity.invitation.InvitationSender.DeliveryStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Tenant-scoped user, role and invitation management (EPIC-02 slice 3b). The tenant is always the verified token's
 * tenant. Every decision is re-checked against the database inside the transaction (caller still an active member
 * holding TENANT_USER_MANAGE), so a token that was valid a moment ago cannot act after its holder lost access.
 *
 * <p>Rules (proposals pending confirmation, see EPIC-02 documentation): only an owner may touch an owner (assign or
 * remove the role, deactivate, re-invite); nobody changes their own roles or status; the last active owner cannot be
 * removed; a tenant user has at least one role.
 */
@Service
public class TenantUserService {

    static final String OWNER = "TENANT_OWNER";
    private static final Logger log = LoggerFactory.getLogger(TenantUserService.class);

    private final MembershipRepository members;
    private final UserRepository users;
    private final AccessRepository access;
    private final InvitationRepository invitationRows;
    private final RefreshTokenRepository refreshTokens;
    private final InvitationService invitations;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final Clock clock;
    private final QuotaService quota;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    public TenantUserService(MembershipRepository members, UserRepository users, AccessRepository access,
                             InvitationRepository invitationRows, RefreshTokenRepository refreshTokens,
                             InvitationService invitations, RlsContext rls, AuditRecorder audit, Clock clock, QuotaService quota,
                             PlatformTransactionManager transactionManager) {
        this.quota = quota;
        this.members = members;
        this.users = users;
        this.access = access;
        this.invitationRows = invitationRows;
        this.refreshTokens = refreshTokens;
        this.invitations = invitations;
        this.rls = rls;
        this.audit = audit;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    // ---- reads ---------------------------------------------------------------------------------------------------

    public PageResponse<MemberResponse> list(UUID callerId, UUID tenantId, String status, String q, int page, int size) {
        AdminSupport.checkPaging(page, size);
        String statusFilter = AdminSupport.statusFilter(status);
        String pattern = AdminSupport.searchPattern(q);
        return readTx.execute(s -> {
            rls.apply(tenantId, callerId, false);
            List<MemberRow> rows = members.listMembers(tenantId, statusFilter, pattern, size, page * size);
            long total = members.countMembers(tenantId, statusFilter, pattern);
            return new PageResponse<>(toResponses(tenantId, rows), page, size, total, AdminSupport.totalPages(total, size));
        });
    }

    public MemberResponse get(UUID callerId, UUID tenantId, UUID userId) {
        return readTx.execute(s -> {
            rls.apply(tenantId, callerId, false);
            return toResponse(tenantId, requireMember(tenantId, userId));
        });
    }

    public List<RoleResponse> roles() {
        return members.tenantRoles().stream()
                .map(r -> new RoleResponse(r.code(), r.name(), r.description(), r.permissions())).toList();
    }

    // ---- invite --------------------------------------------------------------------------------------------------

    public InvitedMemberResponse invite(UUID callerId, UUID tenantId, String email, String displayName, List<String> roleCodes) {
        String normalised = AdminSupport.normaliseEmail(email);
        String name = AdminSupport.cleanName(displayName);
        record Created(MemberResponse member, Issued issued) {}
        Created created;
        try {
            created = tx.execute(s -> {
                Set<String> callerRoles = lockAndRequireManager(callerId, tenantId);
                Set<String> roles = validateRoles(roleCodes);
                requireOwnerForOwnerRole(callerRoles, roles.contains(OWNER));
                if (users.findByEmail(normalised).isPresent()) {
                    throw userExists();
                }
                quota.requireUserSeat(tenantId);
                UUID userId = users.insertInvited(normalised, name, "TENANT", callerId);
                members.insertMembership(tenantId, userId, "INVITED");
                members.addRoles(tenantId, userId, roles, callerId);
                Issued issued = invitations.issue(userId, tenantId, callerId);
                audit.record(new AuditEvent(tenantId, callerId, "USER_INVITED", "USER", userId.toString(),
                        AuditOutcome.SUCCESS, Map.of("roles", List.copyOf(roles))));
                return new Created(toResponse(tenantId, requireMember(tenantId, userId)), issued);
            });
        } catch (DuplicateKeyException e) {
            throw userExists(); // two concurrent invitations for the same e-mail
        }
        DeliveryStatus delivery = invitations.deliver(created.issued(), normalised, name);
        log.info("User invited tenantId={} userId={} delivery={}", tenantId, created.member().userId(), delivery);
        return new InvitedMemberResponse(created.member(), info(created.issued(), delivery));
    }

    public InvitedMemberResponse reinvite(UUID callerId, UUID tenantId, UUID userId) {
        record Reissued(MemberResponse member, Issued issued, String email, String name) {}
        Reissued result = tx.execute(s -> {
            Set<String> callerRoles = lockAndRequireManager(callerId, tenantId);
            MemberRow target = requireMember(tenantId, userId);
            UserRow account = users.findById(userId).orElseThrow(TenantUserService::notFound);
            requireOwnerWhenTargetIsOwner(callerRoles, tenantId, userId);
            boolean neverAccepted = "INVITED".equals(account.status());
            if (!neverAccepted || !("INVITED".equals(target.status()) || "DEACTIVATED".equals(target.status()))) {
                throw ApiException.conflict("INVITATION_NOT_APPLICABLE",
                        "A new invitation can only be sent to a user who has not accepted the first one.");
            }
            if ("DEACTIVATED".equals(target.status())) {
                quota.requireUserSeat(tenantId);
                members.setMembershipStatus(tenantId, userId, "INVITED");
            }
            Issued issued = invitations.issue(userId, tenantId, callerId);
            audit.record(new AuditEvent(tenantId, callerId, "INVITATION_RESENT", "USER", userId.toString(),
                    AuditOutcome.SUCCESS, Map.of()));
            return new Reissued(toResponse(tenantId, requireMember(tenantId, userId)), issued, account.email(),
                    account.displayName());
        });
        DeliveryStatus delivery = invitations.deliver(result.issued(), result.email(), result.name());
        return new InvitedMemberResponse(result.member(), info(result.issued(), delivery));
    }

    // ---- roles ---------------------------------------------------------------------------------------------------

    public MemberResponse setRoles(UUID callerId, UUID tenantId, UUID userId, List<String> roleCodes) {
        return tx.execute(s -> {
            Set<String> callerRoles = lockAndRequireManager(callerId, tenantId);
            MemberRow target = requireMember(tenantId, userId);
            Set<String> requested = validateRoles(roleCodes);
            if (userId.equals(callerId)) {
                throw ApiException.conflict("CANNOT_CHANGE_OWN_ROLES", "You cannot change your own roles.");
            }
            if ("DEACTIVATED".equals(target.status())) {
                throw ApiException.conflict("USER_DEACTIVATED", "Reactivate the user before changing their roles.");
            }
            Set<String> current = new TreeSet<>(access.tenantRoleCodes(tenantId, userId));
            Set<String> added = new TreeSet<>(requested);
            added.removeAll(current);
            Set<String> removed = new TreeSet<>(current);
            removed.removeAll(requested);
            if (added.isEmpty() && removed.isEmpty()) {
                return toResponse(tenantId, target);
            }
            if (!callerRoles.contains(OWNER) && (current.contains(OWNER) || requested.contains(OWNER))) {
                throw ownerRequired();
            }
            if (removed.contains(OWNER) && "ACTIVE".equals(target.status())
                    && members.countActiveOwners(tenantId, userId) == 0) {
                throw lastOwner();
            }
            members.removeRoles(tenantId, userId, removed);
            members.addRoles(tenantId, userId, added, callerId);
            audit.record(new AuditEvent(tenantId, callerId, "ROLES_CHANGED", "USER", userId.toString(),
                    AuditOutcome.SUCCESS, Map.of("added", List.copyOf(added), "removed", List.copyOf(removed))));
            return toResponse(tenantId, requireMember(tenantId, userId));
        });
    }

    // ---- status --------------------------------------------------------------------------------------------------

    public MemberResponse setStatus(UUID callerId, UUID tenantId, UUID userId, String target) {
        if (!"ACTIVE".equals(target) && !"DEACTIVATED".equals(target)) {
            throw ApiException.validation("status", "Must be ACTIVE or DEACTIVATED.");
        }
        return tx.execute(s -> {
            Set<String> callerRoles = lockAndRequireManager(callerId, tenantId);
            MemberRow member = requireMember(tenantId, userId);
            if (userId.equals(callerId)) {
                throw ApiException.conflict("CANNOT_CHANGE_OWN_STATUS", "You cannot change your own status.");
            }
            requireOwnerWhenTargetIsOwner(callerRoles, tenantId, userId);
            Instant now = clock.instant();
            if (target.equals(member.status())) {
                return toResponse(tenantId, member);
            }
            if ("DEACTIVATED".equals(target)) {
                boolean owner = access.tenantRoleCodes(tenantId, userId).contains(OWNER);
                if (owner && "ACTIVE".equals(member.status()) && members.countActiveOwners(tenantId, userId) == 0) {
                    throw lastOwner();
                }
                members.setMembershipStatus(tenantId, userId, "DEACTIVATED");
                invitationRows.revokePending(userId, tenantId, now);
                refreshTokens.revokeAllForUserInTenant(userId, tenantId, now, "MEMBERSHIP_DEACTIVATED");
                audit.record(new AuditEvent(tenantId, callerId, "USER_DEACTIVATED", "USER", userId.toString(),
                        AuditOutcome.SUCCESS, Map.of("previousStatus", member.status())));
            } else {
                // ACTIVE: only a user who has accepted an invitation before can be switched back on.
                UserRow account = users.findById(userId).orElseThrow(TenantUserService::notFound);
                if (!"DEACTIVATED".equals(member.status()) || !account.isActive()) {
                    throw ApiException.conflict("USER_NOT_ACCEPTED",
                            "This user has not accepted an invitation yet. Send a new invitation instead.");
                }
                quota.requireUserSeat(tenantId);
                members.setMembershipStatus(tenantId, userId, "ACTIVE");
                audit.record(new AuditEvent(tenantId, callerId, "USER_REACTIVATED", "USER", userId.toString(),
                        AuditOutcome.SUCCESS, Map.of()));
            }
            return toResponse(tenantId, requireMember(tenantId, userId));
        });
    }

    // ---- shared checks ----------------------------------------------------------------------------------------------

    /** Sets the security context, serialises owner decisions for the tenant and re-verifies the caller in the database. */
    private Set<String> lockAndRequireManager(UUID callerId, UUID tenantId) {
        rls.apply(tenantId, callerId, false);
        members.lockTenant(tenantId);
        if (!access.isActiveMemberOfActiveTenant(callerId, tenantId)
                || !access.tenantPermissionCodes(tenantId, callerId).contains(IdentityPermissions.TENANT_USER_MANAGE)) {
            throw ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action.");
        }
        return new TreeSet<>(access.tenantRoleCodes(tenantId, callerId));
    }

    private MemberRow requireMember(UUID tenantId, UUID userId) {
        // Same answer for "no such user" and "a user of another tenant": nothing is revealed about other tenants.
        return members.findMember(tenantId, userId).orElseThrow(TenantUserService::notFound);
    }

    private Set<String> validateRoles(List<String> requested) {
        Set<String> known = members.tenantRoles().stream().map(r -> r.code()).collect(Collectors.toSet());
        Set<String> result = new TreeSet<>();
        for (String code : requested) {
            String trimmed = code == null ? "" : code.trim();
            if (!known.contains(trimmed)) {
                throw ApiException.validation("roles", "Unknown role: " + abbreviate(trimmed));
            }
            result.add(trimmed);
        }
        if (result.isEmpty()) {
            throw ApiException.validation("roles", "At least one role is required.");
        }
        return result;
    }

    private void requireOwnerWhenTargetIsOwner(Set<String> callerRoles, UUID tenantId, UUID targetId) {
        if (!callerRoles.contains(OWNER) && access.tenantRoleCodes(tenantId, targetId).contains(OWNER)) {
            throw ownerRequired();
        }
    }

    private static void requireOwnerForOwnerRole(Set<String> callerRoles, boolean grantsOwner) {
        if (grantsOwner && !callerRoles.contains(OWNER)) {
            throw ownerRequired();
        }
    }

    private List<MemberResponse> toResponses(UUID tenantId, List<MemberRow> rows) {
        Map<UUID, List<String>> roles = members.rolesByUser(tenantId, rows.stream().map(MemberRow::userId).toList());
        List<MemberResponse> out = new ArrayList<>();
        for (MemberRow r : rows) {
            out.add(map(r, roles.getOrDefault(r.userId(), List.of())));
        }
        return out;
    }

    private MemberResponse toResponse(UUID tenantId, MemberRow row) {
        return map(row, members.rolesByUser(tenantId, List.of(row.userId())).getOrDefault(row.userId(), List.of()));
    }

    private static MemberResponse map(MemberRow r, List<String> roles) {
        return new MemberResponse(r.userId(), r.email(), r.displayName(), r.status(), r.accountStatus(), roles,
                r.joinedAt(), r.lastLoginAt(), r.invitationExpiresAt());
    }

    private static InvitationInfo info(Issued issued, DeliveryStatus delivery) {
        return new InvitationInfo(issued.expiresAt(), delivery.name());
    }

    private static String abbreviate(String s) {
        return s.length() > 50 ? s.substring(0, 50) : s;
    }

    private static ApiException notFound() {
        return ApiException.notFound("USER_NOT_FOUND", "The user was not found.");
    }

    private static ApiException userExists() {
        return ApiException.conflict("USER_ALREADY_EXISTS", "A user with this e-mail address already exists.");
    }

    private static ApiException ownerRequired() {
        return ApiException.forbidden("OWNER_REQUIRED", "Only a tenant owner can change an owner or grant the owner role.");
    }

    private static ApiException lastOwner() {
        return ApiException.conflict("LAST_OWNER", "The tenant must keep at least one active owner.");
    }
}
