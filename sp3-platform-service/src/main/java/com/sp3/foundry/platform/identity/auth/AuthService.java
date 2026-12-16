package com.sp3.foundry.platform.identity.auth;

import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.IdentityProperties;
import com.sp3.foundry.platform.identity.TokenHasher;
import com.sp3.foundry.platform.identity.data.AccessRepository;
import com.sp3.foundry.platform.identity.data.AccessRepository.TenantAccess;
import com.sp3.foundry.platform.identity.data.InvitationRepository;
import com.sp3.foundry.platform.identity.data.InvitationRepository.InvitationRow;
import com.sp3.foundry.platform.identity.data.RefreshTokenRepository;
import com.sp3.foundry.platform.identity.data.RefreshTokenRepository.TokenRow;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.identity.data.UserRepository;
import com.sp3.foundry.platform.identity.data.UserRow;
import com.sp3.foundry.platform.identity.jwt.AccessTokenService;
import com.sp3.foundry.platform.identity.jwt.AccessTokenService.IssuedToken;
import com.sp3.foundry.platform.identity.password.PasswordService;
import com.sp3.foundry.platform.tenant.TenantService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Authentication use cases (EPIC-02): login, refresh, logout, password change and invitation acceptance.
 *
 * <p>Failures that must leave a trace (failed-login counters, token-family revocation, audit entries) are returned as
 * outcomes from inside the transaction so they COMMIT, and are turned into HTTP errors only afterwards. All credential
 * failures return the same generic 401 so the API does not reveal whether an account exists.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final String GENERIC_LOGIN_FAILURE = "The e-mail or password is incorrect.";

    /** A new session: the access token for the response body and the refresh secret for the HttpOnly cookie. */
    public record Session(IssuedToken accessToken, String refreshSecret, AccessContext user) {}

    private record Outcome(Session session, boolean tenantSelectionRequired) {
        static Outcome success(Session s) { return new Outcome(s, false); }
        static Outcome failure() { return new Outcome(null, false); }
        static Outcome selection() { return new Outcome(null, true); }
    }

    private final ObjectProvider<AccessTokenService> tokens;
    private final UserRepository users;
    private final AccessRepository access;
    private final InvitationRepository invitations;
    private final RefreshTokenRepository refreshTokens;
    private final IdentityReadService identity;
    private final PasswordService passwords;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final TenantService tenants;
    private final IdentityProperties properties;
    private final Clock clock;
    private final TransactionTemplate tx;

    public AuthService(ObjectProvider<AccessTokenService> tokens, UserRepository users, AccessRepository access,
                       InvitationRepository invitations, RefreshTokenRepository refreshTokens,
                       IdentityReadService identity, PasswordService passwords, RlsContext rls, AuditRecorder audit,
                       TenantService tenants, IdentityProperties properties, Clock clock,
                       PlatformTransactionManager transactionManager) {
        this.tokens = tokens;
        this.users = users;
        this.access = access;
        this.invitations = invitations;
        this.refreshTokens = refreshTokens;
        this.identity = identity;
        this.passwords = passwords;
        this.rls = rls;
        this.audit = audit;
        this.tenants = tenants;
        this.properties = properties;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
    }

    // ---- login -------------------------------------------------------------------------------------------------

    public Session login(String email, String password, UUID requestedTenant) {
        AccessTokenService issuer = requireIssuer();
        Outcome outcome = tx.execute(status -> attemptLogin(issuer, email, password, requestedTenant));
        if (outcome == null || outcome.session() == null) {
            if (outcome != null && outcome.tenantSelectionRequired()) {
                throw ApiException.conflict("TENANT_SELECTION_REQUIRED",
                        "This account belongs to several tenants. Provide the tenantId to sign in to.");
            }
            throw ApiException.unauthorized("INVALID_CREDENTIALS", GENERIC_LOGIN_FAILURE);
        }
        return outcome.session();
    }

    private Outcome attemptLogin(AccessTokenService issuer, String email, String password, UUID requestedTenant) {
        Instant now = clock.instant();
        UserRow user = users.findByEmail(email.trim().toLowerCase(Locale.ROOT)).orElse(null);
        if (user == null) {
            passwords.spendComparableTime(password);
            auditLoginFailure(null, null, "UNKNOWN_ACCOUNT");
            return Outcome.failure();
        }
        if (user.lockedUntil() != null) {
            if (now.isBefore(user.lockedUntil())) {
                passwords.spendComparableTime(password);
                auditLoginFailure(user.id(), null, "ACCOUNT_LOCKED");
                return Outcome.failure();
            }
            users.clearFailures(user.id()); // the lockout has ended: start counting afresh
        }
        if (!user.isActive() || user.passwordHash() == null) {
            passwords.spendComparableTime(password);
            auditLoginFailure(user.id(), null, "ACCOUNT_NOT_ACTIVE");
            return Outcome.failure();
        }
        if (!passwords.matches(password, user.passwordHash())) {
            boolean locked = users.recordFailedLogin(user.id(), now, properties.maxFailedLogins(), properties.lockoutDuration());
            auditLoginFailure(user.id(), null, "BAD_PASSWORD");
            if (locked) {
                audit.record(new AuditEvent(null, user.id(), "ACCOUNT_LOCKED", "USER", user.id().toString(),
                        AuditOutcome.FAILURE, Map.of("reason", "TOO_MANY_FAILED_LOGINS")));
            }
            return Outcome.failure();
        }

        UUID tenantId = null;
        if (!user.isPlatform()) {
            rls.apply(null, user.id(), false);
            List<TenantAccess> available = access.activeTenants(user.id());
            if (requestedTenant != null) {
                tenantId = available.stream().map(TenantAccess::tenantId).filter(requestedTenant::equals).findFirst().orElse(null);
            } else if (available.size() == 1) {
                tenantId = available.get(0).tenantId();
            } else if (available.size() > 1) {
                return Outcome.selection();
            }
            if (tenantId == null) {
                auditLoginFailure(user.id(), null, "NO_ACTIVE_TENANT_ACCESS");
                return Outcome.failure();
            }
        }

        users.recordSuccessfulLogin(user.id(), now);
        Session session = newSession(issuer, user.id(), tenantId, UUID.randomUUID(), now, now.plus(properties.refreshAbsoluteTtl()));
        audit.record(new AuditEvent(tenantId, user.id(), "LOGIN_SUCCEEDED", "USER", user.id().toString(),
                AuditOutcome.SUCCESS, Map.of()));
        return Outcome.success(session);
    }

    private void auditLoginFailure(UUID userId, UUID tenantId, String reason) {
        // Never the e-mail or password: only the user id when the account is known, and a reason category.
        audit.record(new AuditEvent(tenantId, userId, "LOGIN_FAILED", "USER", userId == null ? null : userId.toString(),
                AuditOutcome.FAILURE, Map.of("reason", reason)));
    }

    private Session newSession(AccessTokenService issuer, UUID userId, UUID tenantId, UUID familyId, Instant now,
                               Instant absoluteExpiry) {
        String secret = TokenHasher.newSecret();
        Instant idleExpiry = now.plus(properties.refreshIdleTtl());
        Instant expiry = idleExpiry.isAfter(absoluteExpiry) ? absoluteExpiry : idleExpiry;
        refreshTokens.insert(userId, tenantId, familyId, TokenHasher.hash(secret), now, expiry, absoluteExpiry);
        IssuedToken access = issuer.issue(userId, tenantId);
        AccessContext ctx = identity.load(userId, tenantId)
                .orElseThrow(() -> new IllegalStateException("A session was created for a user without access."));
        return new Session(access, secret, ctx);
    }

    // ---- refresh and logout --------------------------------------------------------------------------------------

    public Session refresh(String refreshSecret) {
        AccessTokenService issuer = requireIssuer();
        if (refreshSecret == null || refreshSecret.isBlank() || refreshSecret.length() > 200) {
            throw ApiException.unauthorized("INVALID_REFRESH_TOKEN", "The session has expired. Sign in again.");
        }
        Outcome outcome = tx.execute(status -> attemptRefresh(issuer, refreshSecret));
        if (outcome == null || outcome.session() == null) {
            throw ApiException.unauthorized("INVALID_REFRESH_TOKEN", "The session has expired. Sign in again.");
        }
        return outcome.session();
    }

    private Outcome attemptRefresh(AccessTokenService issuer, String secret) {
        Instant now = clock.instant();
        TokenRow row = refreshTokens.findByHashForUpdate(TokenHasher.hash(secret)).orElse(null);
        if (row == null) {
            return Outcome.failure();
        }
        if (row.revokedAt() != null || row.rotatedAt() != null) {
            // A token that was already used or revoked is presented again: assume theft and end the whole family.
            refreshTokens.revokeFamily(row.familyId(), now, "REUSE_DETECTED");
            audit.record(new AuditEvent(row.tenantId(), row.userId(), "REFRESH_TOKEN_REUSE_DETECTED", "USER",
                    row.userId().toString(), AuditOutcome.FAILURE, Map.of()));
            return Outcome.failure();
        }
        if (!now.isBefore(row.expiresAt()) || !now.isBefore(row.absoluteExpiresAt())) {
            return Outcome.failure();
        }
        if (identity.load(row.userId(), row.tenantId()).isEmpty()) {
            refreshTokens.revokeFamily(row.familyId(), now, "ACCESS_REMOVED");
            return Outcome.failure();
        }
        refreshTokens.markRotated(row.id(), now);
        return Outcome.success(newSession(issuer, row.userId(), row.tenantId(), row.familyId(), now, row.absoluteExpiresAt()));
    }

    /** Always succeeds from the caller's point of view; unknown or missing tokens are ignored. */
    public void logout(String refreshSecret) {
        if (refreshSecret == null || refreshSecret.isBlank() || refreshSecret.length() > 200) {
            return;
        }
        tx.executeWithoutResult(status -> {
            Instant now = clock.instant();
            refreshTokens.findByHashForUpdate(TokenHasher.hash(refreshSecret)).ifPresent(row -> {
                refreshTokens.revokeFamily(row.familyId(), now, "LOGOUT");
                audit.record(new AuditEvent(row.tenantId(), row.userId(), "LOGOUT", "USER", row.userId().toString(),
                        AuditOutcome.SUCCESS, Map.of()));
            });
        });
    }

    // ---- current user ----------------------------------------------------------------------------------------------

    public Optional<AccessContext> me(UUID userId, UUID tenantId) {
        return identity.load(userId, tenantId);
    }

    // ---- password change ---------------------------------------------------------------------------------------------

    public void changePassword(UUID userId, UUID tenantId, String currentPassword, String newPassword) {
        Boolean currentWasWrong = tx.execute(status -> {
            Instant now = clock.instant();
            UserRow user = users.findByIdForUpdate(userId)
                    .orElseThrow(() -> ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action."));
            if (!passwords.matches(currentPassword, user.passwordHash())) {
                users.recordFailedLogin(userId, now, properties.maxFailedLogins(), properties.lockoutDuration());
                audit.record(new AuditEvent(tenantId, userId, "PASSWORD_CHANGE_FAILED", "USER", userId.toString(),
                        AuditOutcome.FAILURE, Map.of("reason", "CURRENT_PASSWORD_INCORRECT")));
                return true;
            }
            List<String> problems = passwords.violations(newPassword, user.email());
            if (passwords.matches(newPassword, user.passwordHash())) {
                problems = List.of("Must be different from the current password.");
            }
            if (!problems.isEmpty()) {
                throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.",
                        problems.stream().map(p -> new FieldIssue("newPassword", p)).toList());
            }
            users.setPassword(userId, passwords.hash(newPassword), false, now);
            refreshTokens.revokeAllForUser(userId, now, "PASSWORD_CHANGED");
            audit.record(new AuditEvent(tenantId, userId, "PASSWORD_CHANGED", "USER", userId.toString(),
                    AuditOutcome.SUCCESS, Map.of()));
            return false;
        });
        if (Boolean.TRUE.equals(currentWasWrong)) {
            throw ApiException.badRequest("INVALID_CURRENT_PASSWORD", "The current password is incorrect.",
                    List.of(new FieldIssue("currentPassword", "Incorrect.")));
        }
    }

    // ---- invitation acceptance -----------------------------------------------------------------------------------------

    public void acceptInvitation(String token, String password) {
        tx.executeWithoutResult(status -> {
            Instant now = clock.instant();
            InvitationRow inv = invitations.findByHashForUpdate(TokenHasher.hash(token.trim())).orElse(null);
            UserRow user = inv == null ? null : users.findByIdForUpdate(inv.userId()).orElse(null);
            String problem = inv == null ? "UNKNOWN" : !"PENDING".equals(inv.status()) ? "NOT_PENDING"
                    : !now.isBefore(inv.expiresAt()) ? "EXPIRED" : (user == null || !"INVITED".equals(user.status())) ? "USER_STATE" : null;
            if (problem != null) {
                // Same response for unknown, used, revoked and expired: nothing is revealed about the token.
                audit.recordIndependently(new AuditEvent(inv == null ? null : inv.tenantId(), null, "INVITATION_REJECTED",
                        "INVITATION", inv == null ? null : inv.id().toString(), AuditOutcome.FAILURE, Map.of("reason", problem)));
                throw ApiException.badRequest("INVITATION_INVALID", "This invitation is invalid or has expired.", List.of());
            }
            List<String> problems = passwords.violations(password, user.email());
            if (!problems.isEmpty()) {
                throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.",
                        problems.stream().map(p -> new FieldIssue("password", p)).toList());
            }
            users.activateWithPassword(user.id(), passwords.hash(password), now);
            if (inv.tenantId() != null) {
                rls.apply(inv.tenantId(), user.id(), false);
                access.activateMembership(inv.tenantId(), user.id());
                if (access.tenantRoleCodes(inv.tenantId(), user.id()).contains("TENANT_OWNER")) {
                    tenants.activateWhenOwnerActivates(inv.tenantId(), user.id()); // decision A-08
                }
            }
            invitations.markAccepted(inv.id(), now);
            audit.record(new AuditEvent(inv.tenantId(), user.id(), "INVITATION_ACCEPTED", "USER", user.id().toString(),
                    AuditOutcome.SUCCESS, Map.of()));
            log.info("Invitation accepted userId={} tenantId={}", user.id(), inv.tenantId());
        });
    }

    private AccessTokenService requireIssuer() {
        AccessTokenService issuer = tokens.getIfAvailable();
        if (issuer == null) {
            throw ApiException.serviceUnavailable("AUTH_NOT_CONFIGURED", "Sign-in is not configured on this server.");
        }
        return issuer;
    }
}
