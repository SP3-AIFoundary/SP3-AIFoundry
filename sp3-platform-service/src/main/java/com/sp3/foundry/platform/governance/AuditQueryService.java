package com.sp3.foundry.platform.governance;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.AuditDtos.AuditEntry;
import com.sp3.foundry.platform.governance.AuditDtos.AuditPage;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.subscription.PlatformGuard;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reads the audit log (EPIC-11, FR-AUD-001..). Newest first with keyset paging on (time, id), so a page never repeats or skips entries
 * while new ones are written. A tenant reads only its own entries (the tenant comes from the verified token and from row-level security).
 * Platform operators may read any tenant's trail and the platform's own events; every such read, and every export, is itself audited
 * (decisions E-03, E-04, E-08). Actors are shown by display name; a tenant sees platform operators only as "SP3 platform operator".
 */
@Service
public class AuditQueryService {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 100;
    public static final int MAX_EXPORT_ROWS = 10_000;
    static final String OPERATOR = "SP3 platform operator";

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final RlsContext rls;
    private final PlatformGuard guard;
    private final AuditRecorder audit;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;

    AuditQueryService(JdbcClient jdbc, RlsContext rls, PlatformGuard guard, AuditRecorder audit, ObjectMapper mapper,
            PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.rls = rls;
        this.guard = guard;
        this.audit = audit;
        this.mapper = mapper;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public record Export(byte[] csv, int rows, boolean truncated) {}

    // ---- tenant side ---------------------------------------------------------------------------------------------

    public AuditPage list(UUID caller, UUID tenant, AuditFilter f, String cursor, Integer limit) {
        int size = limit(limit);
        Cursor c = Cursor.parse(cursor);
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            return page(f, tenant, true, c, size);
        });
    }

    public Export export(UUID caller, UUID tenant, AuditFilter f) {
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            List<AuditEntry> rows = fetch(f, tenant, true, null, MAX_EXPORT_ROWS + 1);
            return finishExport(tenant, caller, f, rows);
        });
    }

    // ---- platform side -------------------------------------------------------------------------------------------

    public AuditPage platformList(UUID caller, AuditFilter f, String cursor, Integer limit) {
        int size = limit(limit);
        Cursor c = Cursor.parse(cursor);
        return tx.execute(s -> {
            platform(caller, f.tenantId());
            AuditPage page = page(f, f.tenantId(), false, c, size);
            audit.record(viewed(caller, f.tenantId(), "VIEW"));
            return page;
        });
    }

    public Export platformExport(UUID caller, AuditFilter f) {
        return tx.execute(s -> {
            platform(caller, f.tenantId());
            List<AuditEntry> rows = fetch(f, f.tenantId(), false, null, MAX_EXPORT_ROWS + 1);
            return finishExport(f.tenantId(), caller, f, rows);
        });
    }

    private void platform(UUID caller, UUID tenantFilter) {
        guard.require(caller, GovernancePermissions.PLATFORM_AUDIT_READ);
        rls.apply(null, caller, true);
        if (tenantFilter != null && !jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform.tenants WHERE tenant_id = :t)")
                .param("t", tenantFilter).query(Boolean.class).single()) {
            throw ApiException.notFound("TENANT_NOT_FOUND", "Tenant not found.");
        }
    }

    private AuditEvent viewed(UUID caller, UUID tenant, String mode) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("scope", tenant == null ? "ALL_TENANTS" : "ONE_TENANT");
        details.put("mode", mode);
        return new AuditEvent(tenant, caller, AuditActions.AUDIT_VIEWED_BY_PLATFORM, "TENANT", tenant == null ? null : tenant.toString(),
                AuditOutcome.SUCCESS, details);
    }

    // ---- shared --------------------------------------------------------------------------------------------------

    private Export finishExport(UUID tenant, UUID caller, AuditFilter f, List<AuditEntry> fetched) {
        boolean truncated = fetched.size() > MAX_EXPORT_ROWS;
        List<AuditEntry> rows = truncated ? fetched.subList(0, MAX_EXPORT_ROWS) : fetched;
        byte[] csv = AuditCsv.write(rows, mapper);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("rows", rows.size());
        details.put("truncated", truncated);
        details.put("from", f.from().toString());
        details.put("to", f.to().toString());
        putIfSet(details, "action", f.action());
        putIfSet(details, "resourceType", f.resourceType());
        putIfSet(details, "outcome", f.outcome());
        putIfSet(details, "actorUserId", f.actorUserId());
        putIfSet(details, "resourceId", f.resourceId());
        details.put("by", tenant != null && f.tenantId() == null ? "TENANT" : "PLATFORM");
        audit.record(new AuditEvent(tenant, caller, AuditActions.AUDIT_EXPORTED, "AUDIT_LOG", null, AuditOutcome.SUCCESS, details));
        return new Export(csv, rows.size(), truncated);
    }

    private static void putIfSet(Map<String, Object> m, String key, Object value) {
        if (value != null) {
            m.put(key, value.toString());
        }
    }

    private AuditPage page(AuditFilter f, UUID tenant, boolean tenantViewer, Cursor cursor, int size) {
        List<AuditEntry> rows = fetch(f, tenant, tenantViewer, cursor, size + 1);
        String next = null;
        if (rows.size() > size) {
            rows = new ArrayList<>(rows.subList(0, size));
            AuditEntry last = rows.get(rows.size() - 1);
            next = Cursor.encode(last.occurredAt(), last.auditId());
        }
        return new AuditPage(rows, next, f.from(), f.to(), size);
    }

    private List<AuditEntry> fetch(AuditFilter f, UUID tenant, boolean tenantViewer, Cursor cursor, int fetchSize) {
        StringBuilder sql = new StringBuilder("""
                SELECT a.audit_id, a.created_at, a.tenant_id, a.actor_user_id, a.action, a.resource_type, a.resource_id, a.outcome,
                       a.details_json::text AS details, a.trace_id, u.user_type, u.display_name
                FROM governance.audit_logs a
                LEFT JOIN identity.users u ON u.user_id = a.actor_user_id
                WHERE a.created_at >= :from AND a.created_at < :to
                """);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("from", Timestamp.from(f.from()));
        params.put("to", Timestamp.from(f.to()));
        if (tenant != null) {
            sql.append(" AND a.tenant_id = :tenant");
            params.put("tenant", tenant);
        }
        if (f.action() != null) {
            sql.append(" AND a.action = :action");
            params.put("action", f.action());
        }
        if (f.actorUserId() != null) {
            sql.append(" AND a.actor_user_id = :actor");
            params.put("actor", f.actorUserId());
        }
        if (f.resourceType() != null) {
            sql.append(" AND a.resource_type = :rtype");
            params.put("rtype", f.resourceType());
        }
        if (f.resourceId() != null) {
            sql.append(" AND a.resource_id = :rid");
            params.put("rid", f.resourceId());
        }
        if (f.outcome() != null) {
            sql.append(" AND a.outcome = :outcome");
            params.put("outcome", f.outcome());
        }
        if (cursor != null) {
            sql.append(" AND (a.created_at, a.audit_id) < (:cts, :cid)");
            params.put("cts", Timestamp.from(cursor.at()));
            params.put("cid", cursor.id());
        }
        sql.append(" ORDER BY a.created_at DESC, a.audit_id DESC LIMIT :limit");
        params.put("limit", fetchSize);
        return jdbc.sql(sql.toString()).params(params).query((rs, n) -> entry(rs, tenantViewer)).list();
    }

    private AuditEntry entry(ResultSet rs, boolean tenantViewer) throws SQLException {
        UUID actor = rs.getObject("actor_user_id", UUID.class);
        String type = rs.getString("user_type");
        String name = rs.getString("display_name");
        String kind;
        UUID shownActor = actor;
        String shownName;
        if (actor == null) {
            kind = "SYSTEM";
            shownName = null;
        } else if ("PLATFORM".equals(type) || type == null) {
            kind = "PLATFORM_OPERATOR";
            shownName = tenantViewer ? OPERATOR : (name == null ? OPERATOR : name);
            if (tenantViewer) {
                shownActor = null;
            }
        } else {
            kind = "USER";
            shownName = name;
        }
        Map<String, Object> details;
        try {
            details = mapper.readValue(rs.getString("details"), MAP);
        } catch (Exception e) {
            details = Map.of();
        }
        return new AuditEntry(rs.getObject("audit_id", UUID.class), rs.getTimestamp("created_at").toInstant(),
                rs.getObject("tenant_id", UUID.class), shownActor, shownName, kind, rs.getString("action"), rs.getString("resource_type"),
                rs.getString("resource_id"), rs.getString("outcome"), details, rs.getString("trace_id"));
    }

    private static int limit(Integer limit) {
        if (limit == null) {
            return DEFAULT_LIMIT;
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw ApiException.validation("limit", "Must be between 1 and " + MAX_LIMIT + ".");
        }
        return limit;
    }

    /** Opaque page position: time and id of the last entry of the previous page. */
    record Cursor(Instant at, UUID id) {

        static String encode(Instant at, UUID id) {
            return Base64.getUrlEncoder().withoutPadding().encodeToString((at + "|" + id).getBytes(StandardCharsets.UTF_8));
        }

        static Cursor parse(String cursor) {
            if (cursor == null || cursor.isBlank()) {
                return null;
            }
            try {
                String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|");
                return new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
            } catch (RuntimeException e) {
                throw ApiException.validation("cursor", "Not a valid page position.");
            }
        }
    }
}
