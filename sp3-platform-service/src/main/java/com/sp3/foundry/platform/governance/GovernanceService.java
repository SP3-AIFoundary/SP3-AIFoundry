package com.sp3.foundry.platform.governance;

import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.GovernanceDtos.Bound;
import com.sp3.foundry.platform.governance.GovernanceDtos.Bounds;
import com.sp3.foundry.platform.governance.GovernanceDtos.BoundsRequest;
import com.sp3.foundry.platform.governance.GovernanceDtos.BoundsView;
import com.sp3.foundry.platform.governance.GovernanceDtos.LegalHoldRequest;
import com.sp3.foundry.platform.governance.GovernanceDtos.LegalHoldView;
import com.sp3.foundry.platform.governance.GovernanceDtos.RetentionRequest;
import com.sp3.foundry.platform.governance.GovernanceDtos.RetentionView;
import com.sp3.foundry.platform.governance.GovernanceDtos.TenantGovernanceView;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.subscription.PlatformGuard;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Retention periods, the platform's bounds for them, and the legal hold (EPIC-11, decisions E-09 and E-10).
 *
 * <p>Nothing here picks a period: a tenant keeps everything until its owner sets one, and the owner can only choose within the
 * bounds the platform administrator set (also empty at first). A legal hold blocks every purge and every permanent deletion of the
 * tenant, in the database as well as here. Free text (the hold reason) is never copied into the audit log.
 */
@Service
public class GovernanceService {

    private static final Logger log = LoggerFactory.getLogger(GovernanceService.class);
    static final int MAX_DAYS = 36_500;
    static final String CONVERSATION = "CONVERSATION";
    static final String USAGE_RECORD = "USAGE_RECORD";
    static final String OPERATOR = "SP3 platform operator";
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}]");
    static final String RETENTION_NOTE = "An empty period means the data is kept. A period only deletes data older than it, once a day, and never while a legal hold is active.";
    static final String HOLD_NOTE = "While a legal hold is active nothing is purged or permanently deleted, and people cannot delete their own conversations.";

    private final JdbcClient jdbc;
    private final RlsContext rls;
    private final PlatformGuard guard;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;

    GovernanceService(JdbcClient jdbc, RlsContext rls, PlatformGuard guard, AuditRecorder audit, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.rls = rls;
        this.guard = guard;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
    }

    // ---- tenant side ---------------------------------------------------------------------------------------------

    public RetentionView retention(UUID caller, UUID tenant) {
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            return retentionView(tenant);
        });
    }

    public RetentionView setRetention(UUID caller, UUID tenant, RetentionRequest request, Long expectedVersion) {
        if (request == null) {
            throw ApiException.validation("body", "A request body is required.");
        }
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            Bounds bounds = bounds();
            validatePeriod("conversationDays", request.conversationDays(), bounds.conversation());
            validatePeriod("usageRecordDays", request.usageRecordDays(), bounds.usageRecord());
            Optional<long[]> current = jdbc.sql("SELECT version FROM governance.retention_policies WHERE tenant_id = :t FOR UPDATE")
                    .param("t", tenant).query((rs, n) -> new long[] {rs.getLong(1)}).optional();
            Map<String, Object> details = new LinkedHashMap<>();
            if (current.isEmpty()) {
                if (expectedVersion != null && expectedVersion != 0) {
                    throw versionConflict();
                }
                jdbc.sql("INSERT INTO governance.retention_policies (tenant_id, conversation_days, usage_record_days, updated_by) "
                                + "VALUES (:t, :c, :u, :actor)")
                        .param("t", tenant).param("c", request.conversationDays()).param("u", request.usageRecordDays()).param("actor", caller)
                        .update();
                details.put("conversationDaysBefore", null);
                details.put("usageRecordDaysBefore", null);
            } else {
                if (expectedVersion == null) {
                    throw ApiException.preconditionRequired("IF_MATCH_REQUIRED", "The If-Match header with the current ETag of the resource is required.");
                }
                if (expectedVersion != current.get()[0]) {
                    throw versionConflict();
                }
                Map<String, Object> before = jdbc.sql("SELECT conversation_days, usage_record_days FROM governance.retention_policies WHERE tenant_id = :t")
                        .param("t", tenant).query((rs, n) -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("conversationDaysBefore", rs.getObject(1));
                            m.put("usageRecordDaysBefore", rs.getObject(2));
                            return m;
                        }).single();
                details.putAll(before);
                jdbc.sql("UPDATE governance.retention_policies SET conversation_days = :c, usage_record_days = :u, updated_by = :actor, "
                                + "version = version + 1 WHERE tenant_id = :t")
                        .param("t", tenant).param("c", request.conversationDays()).param("u", request.usageRecordDays()).param("actor", caller)
                        .update();
            }
            details.put("conversationDays", request.conversationDays());
            details.put("usageRecordDays", request.usageRecordDays());
            audit.record(new AuditEvent(tenant, caller, AuditActions.RETENTION_POLICY_CHANGED, "TENANT", tenant.toString(), AuditOutcome.SUCCESS, details));
            log.info("RETENTION_POLICY_CHANGED actor={} tenant={}", caller, tenant);
            return retentionView(tenant);
        });
    }

    public LegalHoldView legalHold(UUID caller, UUID tenant) {
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            return holdView(tenant, true);
        });
    }

    public LegalHoldView setLegalHold(UUID caller, UUID tenant, LegalHoldRequest request, Long expectedVersion) {
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            return changeHold(caller, tenant, request, expectedVersion, true);
        });
    }

    // ---- platform side -------------------------------------------------------------------------------------------

    public BoundsView platformBounds(UUID caller) {
        return tx.execute(s -> {
            platform(caller, null, GovernancePermissions.PLATFORM_GOVERNANCE_MANAGE, GovernancePermissions.PLATFORM_AUDIT_READ);
            return boundsView();
        });
    }

    public BoundsView setBounds(UUID caller, BoundsRequest request, Long expectedVersion) {
        if (request == null || request.conversation() == null || request.usageRecord() == null) {
            throw ApiException.validation("body", "Both conversation and usageRecord are required (use null limits for no bound).");
        }
        if (expectedVersion == null) {
            throw ApiException.preconditionRequired("IF_MATCH_REQUIRED", "The If-Match header with the current ETag of the resource is required.");
        }
        return tx.execute(s -> {
            platform(caller, null, GovernancePermissions.PLATFORM_GOVERNANCE_MANAGE);
            List<FieldIssue> issues = new ArrayList<>();
            checkBound(issues, "conversation", request.conversation());
            checkBound(issues, "usageRecord", request.usageRecord());
            if (!issues.isEmpty()) {
                throw ApiException.badRequest("VALIDATION_FAILED", "The bounds are not valid.", issues);
            }
            long version = jdbc.sql("SELECT version FROM governance.retention_bounds FOR UPDATE").query(Long.class).list().stream()
                    .mapToLong(Long::longValue).max().orElse(0);
            if (version != expectedVersion) {
                throw versionConflict();
            }
            Bounds before = bounds();
            writeBound(caller, CONVERSATION, request.conversation());
            writeBound(caller, USAGE_RECORD, request.usageRecord());
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("conversationMinBefore", before.conversation().minDays());
            details.put("conversationMaxBefore", before.conversation().maxDays());
            details.put("usageRecordMinBefore", before.usageRecord().minDays());
            details.put("usageRecordMaxBefore", before.usageRecord().maxDays());
            details.put("conversationMin", request.conversation().minDays());
            details.put("conversationMax", request.conversation().maxDays());
            details.put("usageRecordMin", request.usageRecord().minDays());
            details.put("usageRecordMax", request.usageRecord().maxDays());
            audit.record(new AuditEvent(null, caller, AuditActions.RETENTION_BOUNDS_CHANGED, "PLATFORM", null, AuditOutcome.SUCCESS, details));
            return boundsView();
        });
    }

    public TenantGovernanceView platformTenantView(UUID caller, UUID tenant) {
        return tx.execute(s -> {
            platform(caller, tenant, GovernancePermissions.PLATFORM_GOVERNANCE_MANAGE, GovernancePermissions.PLATFORM_AUDIT_READ);
            return new TenantGovernanceView(retentionView(tenant), holdView(tenant, false));
        });
    }

    public LegalHoldView platformSetLegalHold(UUID caller, UUID tenant, LegalHoldRequest request, Long expectedVersion) {
        return tx.execute(s -> {
            platform(caller, tenant, GovernancePermissions.PLATFORM_GOVERNANCE_MANAGE);
            return changeHold(caller, tenant, request, expectedVersion, false);
        });
    }

    // ---- internals -----------------------------------------------------------------------------------------------

    private void platform(UUID caller, UUID tenant, String... permissions) {
        guard.require(caller, permissions);
        rls.apply(null, caller, true);
        if (tenant != null && !jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform.tenants WHERE tenant_id = :t)").param("t", tenant)
                .query(Boolean.class).single()) {
            throw ApiException.notFound("TENANT_NOT_FOUND", "Tenant not found.");
        }
    }

    private LegalHoldView changeHold(UUID caller, UUID tenant, LegalHoldRequest request, Long expectedVersion, boolean tenantViewer) {
        if (request == null || request.active() == null) {
            throw ApiException.validation("active", "Required: true to place the hold, false to lift it.");
        }
        Optional<long[]> current = jdbc.sql("SELECT version, active::int FROM governance.legal_holds WHERE tenant_id = :t FOR UPDATE")
                .param("t", tenant).query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).optional();
        boolean active = current.isPresent() && current.get()[1] == 1;
        if (current.isPresent()) {
            if (expectedVersion == null) {
                throw ApiException.preconditionRequired("IF_MATCH_REQUIRED", "The If-Match header with the current ETag of the resource is required.");
            }
            if (expectedVersion != current.get()[0]) {
                throw versionConflict();
            }
        } else if (expectedVersion != null && expectedVersion != 0) {
            throw versionConflict();
        }
        if (request.active()) {
            String reason = reason(request.reason());
            if (active) {
                throw ApiException.conflict("LEGAL_HOLD_ALREADY_ACTIVE", "A legal hold is already active.");
            }
            if (current.isEmpty()) {
                jdbc.sql("INSERT INTO governance.legal_holds (tenant_id, active, reason, placed_by) VALUES (:t, true, :r, :actor)")
                        .param("t", tenant).param("r", reason).param("actor", caller).update();
            } else {
                jdbc.sql("UPDATE governance.legal_holds SET active = true, reason = :r, placed_by = :actor, placed_at = now(), "
                                + "lifted_by = NULL, lifted_at = NULL, version = version + 1, updated_at = now() WHERE tenant_id = :t")
                        .param("t", tenant).param("r", reason).param("actor", caller).update();
            }
            audit.record(new AuditEvent(tenant, caller, AuditActions.LEGAL_HOLD_PLACED, "TENANT", tenant.toString(), AuditOutcome.SUCCESS,
                    Map.of("placedBy", tenantViewer ? "TENANT" : "PLATFORM")));
            log.info("LEGAL_HOLD_PLACED actor={} tenant={}", caller, tenant);
        } else {
            if (!active) {
                throw ApiException.conflict("LEGAL_HOLD_NOT_ACTIVE", "No legal hold is active.");
            }
            jdbc.sql("UPDATE governance.legal_holds SET active = false, lifted_by = :actor, lifted_at = now(), version = version + 1, "
                            + "updated_at = now() WHERE tenant_id = :t")
                    .param("t", tenant).param("actor", caller).update();
            audit.record(new AuditEvent(tenant, caller, AuditActions.LEGAL_HOLD_LIFTED, "TENANT", tenant.toString(), AuditOutcome.SUCCESS,
                    Map.of("liftedBy", tenantViewer ? "TENANT" : "PLATFORM")));
            log.info("LEGAL_HOLD_LIFTED actor={} tenant={}", caller, tenant);
        }
        return holdView(tenant, tenantViewer);
    }

    static String reason(String raw) {
        String reason = raw == null ? "" : raw.trim();
        if (reason.isEmpty()) {
            throw ApiException.validation("reason", "A reason is required to place a legal hold.");
        }
        if (reason.length() > 500) {
            throw ApiException.validation("reason", "At most 500 characters.");
        }
        if (CONTROL.matcher(reason).find()) {
            throw ApiException.validation("reason", "Must not contain control characters.");
        }
        return reason;
    }

    private static void validatePeriod(String field, Integer days, Bound bound) {
        if (days == null) {
            return;
        }
        if (days < 1 || days > MAX_DAYS) {
            throw ApiException.validation(field, "Must be between 1 and " + MAX_DAYS + " days, or empty to keep.");
        }
        if (bound.minDays() != null && days < bound.minDays()) {
            throw ApiException.validation(field, "The platform requires at least " + bound.minDays() + " days.");
        }
        if (bound.maxDays() != null && days > bound.maxDays()) {
            throw ApiException.validation(field, "The platform allows at most " + bound.maxDays() + " days.");
        }
    }

    private static void checkBound(List<FieldIssue> issues, String name, Bound b) {
        if (b.minDays() != null && (b.minDays() < 1 || b.minDays() > MAX_DAYS)) {
            issues.add(new FieldIssue(name + ".minDays", "Must be between 1 and " + MAX_DAYS + "."));
        }
        if (b.maxDays() != null && (b.maxDays() < 1 || b.maxDays() > MAX_DAYS)) {
            issues.add(new FieldIssue(name + ".maxDays", "Must be between 1 and " + MAX_DAYS + "."));
        }
        if (b.minDays() != null && b.maxDays() != null && b.minDays() > b.maxDays()) {
            issues.add(new FieldIssue(name + ".minDays", "Must not be more than maxDays."));
        }
    }

    private void writeBound(UUID caller, String kind, Bound b) {
        jdbc.sql("UPDATE governance.retention_bounds SET min_days = :min, max_days = :max, updated_by = :actor, version = version + 1, "
                        + "updated_at = now() WHERE kind = :kind")
                .param("min", b.minDays()).param("max", b.maxDays()).param("actor", caller).param("kind", kind).update();
    }

    private Bounds bounds() {
        Map<String, Bound> m = new LinkedHashMap<>();
        jdbc.sql("SELECT kind, min_days, max_days FROM governance.retention_bounds").query((rs, n) -> {
            m.put(rs.getString(1), new Bound(rs.getObject(2, Integer.class), rs.getObject(3, Integer.class)));
            return null;
        }).list();
        return new Bounds(m.getOrDefault(CONVERSATION, new Bound(null, null)), m.getOrDefault(USAGE_RECORD, new Bound(null, null)));
    }

    private BoundsView boundsView() {
        var meta = jdbc.sql("SELECT coalesce(max(version), 0), max(updated_at) FROM governance.retention_bounds")
                .query((rs, n) -> new Object[] {rs.getLong(1), rs.getTimestamp(2)}).single();
        return new BoundsView(bounds(), (Long) meta[0], meta[1] == null ? null : ((java.sql.Timestamp) meta[1]).toInstant());
    }

    private RetentionView retentionView(UUID tenant) {
        return jdbc.sql("SELECT conversation_days, usage_record_days, version, updated_at FROM governance.retention_policies WHERE tenant_id = :t")
                .param("t", tenant)
                .query((rs, n) -> new RetentionView(rs.getObject(1, Integer.class), rs.getObject(2, Integer.class), bounds(), rs.getLong(3),
                        rs.getTimestamp(4).toInstant(), RETENTION_NOTE))
                .optional().orElseGet(() -> new RetentionView(null, null, bounds(), 0, null, RETENTION_NOTE));
    }

    private LegalHoldView holdView(UUID tenant, boolean tenantViewer) {
        return jdbc.sql("""
                SELECT h.active, h.reason, h.placed_at, h.lifted_at, h.version, pu.user_type AS p_type, pu.display_name AS p_name,
                       lu.user_type AS l_type, lu.display_name AS l_name
                FROM governance.legal_holds h
                JOIN identity.users pu ON pu.user_id = h.placed_by
                LEFT JOIN identity.users lu ON lu.user_id = h.lifted_by
                WHERE h.tenant_id = :t
                """).param("t", tenant).query((rs, n) -> hold(rs, tenantViewer)).optional()
                .orElseGet(() -> new LegalHoldView(false, null, null, null, null, null, 0, HOLD_NOTE));
    }

    private static LegalHoldView hold(ResultSet rs, boolean tenantViewer) throws SQLException {
        boolean active = rs.getBoolean("active");
        return new LegalHoldView(active, rs.getString("reason"), rs.getTimestamp("placed_at").toInstant(), name(rs.getString("p_type"), rs.getString("p_name"), tenantViewer),
                rs.getTimestamp("lifted_at") == null ? null : rs.getTimestamp("lifted_at").toInstant(),
                rs.getString("l_name") == null ? null : name(rs.getString("l_type"), rs.getString("l_name"), tenantViewer), rs.getLong("version"), HOLD_NOTE);
    }

    private static String name(String type, String display, boolean tenantViewer) {
        return tenantViewer && "PLATFORM".equals(type) ? OPERATOR : display;
    }

    private static ApiException versionConflict() {
        return ApiException.conflict("GOVERNANCE_VERSION_CONFLICT", "This was changed by someone else. Reload it and try again.");
    }
}
