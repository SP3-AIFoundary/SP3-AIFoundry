package com.sp3.foundry.platform.tenant;

import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tenant business rules. Authorisation is enforced on the controller; the acting user is passed in explicitly
 * (resolved from the verified authentication), never read from request data.
 */
@Service
public class TenantService {

    static final String RESOURCE_TYPE = "TENANT";
    private static final Logger log = LoggerFactory.getLogger(TenantService.class);

    private final TenantRepository repository;
    private final TenantStatusPolicy policy;
    private final AuditRecorder audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final Set<String> reservedSlugs;

    public TenantService(TenantRepository repository, TenantStatusPolicy policy, AuditRecorder audit,
                         ApplicationEventPublisher events, Clock clock, TenantProperties properties) {
        this.repository = repository;
        this.policy = policy;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
        this.reservedSlugs = properties.reservedSlugs().stream()
                .map(s -> s.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    }

    @Transactional
    public Tenant create(String name, String slug, String description, String ownerContactEmail, UUID actor) {
        String cleanName = name.trim();
        String cleanSlug = slug.trim();
        if (reservedSlugs.contains(cleanSlug)) {
            throw ApiException.validation("slug", "This slug is reserved and cannot be used.");
        }
        if (cleanName.isEmpty()) {
            throw ApiException.validation("name", "Must not be blank.");
        }
        if (repository.existsBySlug(cleanSlug)) {
            throw slugConflict();
        }

        Tenant tenant = Tenant.create(UUID.randomUUID(), cleanName, cleanSlug, blankToNull(description),
                normaliseEmail(ownerContactEmail), actor, clock.instant());
        try {
            tenant = repository.saveAndFlush(tenant);
        } catch (DataIntegrityViolationException e) {
            // Two concurrent requests passed existsBySlug; the unique constraint is the final arbiter.
            if (mentions(e, "uq_tenants_slug")) {
                throw slugConflict();
            }
            throw e;
        }

        audit.record(new AuditEvent(tenant.getId(), actor, "TENANT_CREATED", RESOURCE_TYPE,
                tenant.getId().toString(), AuditOutcome.SUCCESS,
                Map.of("slug", tenant.getSlug(), "status", tenant.getStatus().name())));
        events.publishEvent(new TenantCreated(tenant.getId(), tenant.getSlug()));
        log.info("Tenant created tenantId={} actor={}", tenant.getId(), actor);
        return tenant;
    }

    @Transactional(readOnly = true)
    public Page<Tenant> list(TenantListQuery query) {
        return repository.findAll(
                TenantSpecifications.matching(query.status(), query.q(), query.createdFrom(), query.createdTo()),
                query.pageable());
    }

    @Transactional(readOnly = true)
    public Tenant get(UUID id) {
        return repository.findById(id).orElseThrow(TenantService::notFound);
    }

    @Transactional
    public Tenant updateDetails(UUID id, String name, String description, String ownerContactEmail,
                                long expectedVersion, UUID actor) {
        if (name == null && description == null && ownerContactEmail == null) {
            throw ApiException.validation("body", "Provide at least one field to update.");
        }
        Tenant tenant = repository.findById(id).orElseThrow(TenantService::notFound);
        requireVersion(tenant, expectedVersion);
        if (tenant.getStatus() == TenantStatus.CLOSED) {
            throw ApiException.conflict("TENANT_CLOSED", "A closed tenant can no longer be modified.");
        }

        String newName = tenant.getName();
        String newDescription = tenant.getDescription();
        String newEmail = tenant.getOwnerContactEmail();
        List<String> changed = new ArrayList<>();
        if (name != null) {
            String trimmed = name.trim();
            if (trimmed.isEmpty()) {
                throw ApiException.validation("name", "Must not be blank.");
            }
            if (!trimmed.equals(newName)) {
                newName = trimmed;
                changed.add("name");
            }
        }
        if (description != null) {
            String d = blankToNull(description);
            if (!java.util.Objects.equals(d, newDescription)) {
                newDescription = d;
                changed.add("description");
            }
        }
        if (ownerContactEmail != null) {
            String e = normaliseEmail(ownerContactEmail);
            if (!e.equals(newEmail)) {
                newEmail = e;
                changed.add("ownerContactEmail");
            }
        }
        if (changed.isEmpty()) {
            return tenant; // nothing changed: no write, no audit noise
        }

        tenant.updateDetails(newName, newDescription, newEmail, actor, clock.instant());
        tenant = repository.saveAndFlush(tenant);
        // Field names only: values (notably the e-mail address) stay out of the audit trail.
        audit.record(new AuditEvent(tenant.getId(), actor, "TENANT_UPDATED", RESOURCE_TYPE,
                tenant.getId().toString(), AuditOutcome.SUCCESS, Map.of("changedFields", changed)));
        return tenant;
    }

    @Transactional
    public Tenant changeStatus(UUID id, TenantStatus target, String reason, long expectedVersion, UUID actor) {
        Tenant tenant = repository.findById(id).orElseThrow(TenantService::notFound);
        requireVersion(tenant, expectedVersion);
        TenantStatus from = tenant.getStatus();

        if (!policy.isAllowed(from, target)) {
            // The business transaction rolls back, but the rejected attempt is still worth auditing.
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("from", from.name());
            details.put("to", target.name());
            audit.recordIndependently(new AuditEvent(tenant.getId(), actor, "TENANT_STATUS_CHANGE_REJECTED",
                    RESOURCE_TYPE, tenant.getId().toString(), AuditOutcome.FAILURE, details));
            String message = from == TenantStatus.CLOSED
                    ? "A closed tenant cannot be reactivated or changed."
                    : "A tenant cannot move from " + from + " to " + target + ".";
            throw ApiException.conflict("INVALID_TENANT_TRANSITION", message);
        }

        String cleanReason = reason == null ? null : reason.trim();
        if (policy.requiresReason(target) && (cleanReason == null || cleanReason.isEmpty())) {
            throw ApiException.validation("reason", "A reason is required when moving a tenant to " + target + ".");
        }

        tenant.changeStatus(target, actor, clock.instant());
        tenant = repository.saveAndFlush(tenant);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("from", from.name());
        details.put("to", target.name());
        if (cleanReason != null && !cleanReason.isEmpty()) {
            details.put("reason", cleanReason);
        }
        audit.record(new AuditEvent(tenant.getId(), actor, "TENANT_STATUS_CHANGED", RESOURCE_TYPE,
                tenant.getId().toString(), AuditOutcome.SUCCESS, details));
        log.info("Tenant status changed tenantId={} from={} to={} actor={}", tenant.getId(), from, target, actor);
        return tenant;
    }

    /**
     * EPIC-02 (decision A-08): a PENDING tenant becomes ACTIVE when its initial owner activates the account.
     * tenants.updated_by is a required foreign key to a user, so the acting owner is recorded as the actor; the audit
     * entry states the trigger. Any other state is left untouched.
     */
    @Transactional
    public void activateWhenOwnerActivates(UUID tenantId, UUID ownerUserId) {
        Tenant tenant = repository.findById(tenantId).orElse(null);
        if (tenant == null || tenant.getStatus() != TenantStatus.PENDING) {
            return;
        }
        changeStatus(tenantId, TenantStatus.ACTIVE, "Initial owner activated the account", tenant.getVersion(), ownerUserId);
    }

    private static void requireVersion(Tenant tenant, long expected) {
        if (tenant.getVersion() == null || tenant.getVersion() != expected) {
            throw ApiException.conflict("TENANT_VERSION_CONFLICT",
                    "The resource was changed by someone else. Reload it and try again.");
        }
    }

    private static ApiException notFound() {
        // Same response for "does not exist" and "not visible to you": nothing is disclosed about other tenants.
        return ApiException.notFound("TENANT_NOT_FOUND", "The tenant was not found.");
    }

    private static ApiException slugConflict() {
        return ApiException.conflict("TENANT_SLUG_CONFLICT", "A tenant with this slug already exists.");
    }

    private static String normaliseEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean mentions(Throwable t, String text) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c.getMessage() != null && c.getMessage().contains(text)) {
                return true;
            }
        }
        return false;
    }
}
