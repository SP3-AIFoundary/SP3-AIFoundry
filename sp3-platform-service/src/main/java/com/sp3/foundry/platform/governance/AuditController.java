package com.sp3.foundry.platform.governance;

import com.sp3.foundry.platform.governance.AuditDtos.ActionList;
import com.sp3.foundry.platform.governance.AuditDtos.AuditPage;
import com.sp3.foundry.platform.identity.admin.CallerContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Audit trail viewer and export (EPIC-11). The tenant endpoints have no tenant parameter: the tenant is the one in the verified token.
 * Platform endpoints may narrow to one tenant; reading a tenant's trail and exporting are themselves audited.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Audit", description = "Audit trail viewer and CSV export (EPIC-11)")
@SecurityRequirement(name = "bearerAuth")
public class AuditController {

    private static final String FILTERS = " Filters: from and to (ISO-8601 instants, default the last 7 days, at most 92 days), action, actorUserId, resourceType, "
            + "resourceId, outcome (SUCCESS, FAILURE, DENIED). Newest first.";

    private final AuditQueryService service;
    private final CallerContext caller;
    private final Clock clock;

    public AuditController(AuditQueryService service, CallerContext caller, Clock clock) {
        this.service = service;
        this.caller = caller;
        this.clock = clock;
    }

    @GetMapping("/audit-logs")
    @PreAuthorize(GovernancePermissions.CAN_READ_AUDIT)
    @Operation(summary = "Audit trail of the own tenant",
            description = "Keyset paging: pass nextCursor back as cursor. limit 1..100 (default 50). Actors appear by display name; platform operators appear as 'SP3 platform operator'." + FILTERS)
    public AuditPage list(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) String action, @RequestParam(required = false) UUID actorUserId,
            @RequestParam(required = false) String resourceType, @RequestParam(required = false) String resourceId,
            @RequestParam(required = false) String outcome, @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit) {
        AuditFilter f = AuditFilter.of(clock, from, to, action, actorUserId, resourceType, resourceId, outcome, null);
        return service.list(caller.userId(), caller.requireTenantId(), f, cursor, limit);
    }

    @GetMapping("/audit-logs/actions")
    @PreAuthorize("hasAnyAuthority('" + GovernancePermissions.TENANT_AUDIT_READ + "','" + GovernancePermissions.PLATFORM_AUDIT_READ + "')")
    @Operation(summary = "Known audit action codes", description = "For the filter drop-down. The action filter accepts any code of the right shape.")
    public ActionList actions() {
        return new ActionList(AuditActions.ALL);
    }

    @GetMapping(value = "/audit-logs/export", produces = "text/csv")
    @PreAuthorize(GovernancePermissions.CAN_READ_AUDIT)
    @Operation(summary = "Export the audit trail of the own tenant as CSV",
            description = "At most 10 000 rows; the header X-Export-Truncated is true when more matched (narrow the filter). The export is audited (AUDIT_EXPORTED: filters and row count only)." + FILTERS)
    public ResponseEntity<byte[]> export(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) String action, @RequestParam(required = false) UUID actorUserId,
            @RequestParam(required = false) String resourceType, @RequestParam(required = false) String resourceId,
            @RequestParam(required = false) String outcome) {
        AuditFilter f = AuditFilter.of(clock, from, to, action, actorUserId, resourceType, resourceId, outcome, null);
        return csv(service.export(caller.userId(), caller.requireTenantId(), f));
    }

    @GetMapping("/platform/audit-logs")
    @PreAuthorize(GovernancePermissions.CAN_READ_PLATFORM_AUDIT)
    @Operation(summary = "Audit trail across tenants (or one tenant), including platform events",
            description = "Optional tenantId. Reading is itself audited (AUDIT_VIEWED_BY_PLATFORM, visible to the tenant)." + FILTERS)
    public AuditPage platformList(@RequestParam(required = false) UUID tenantId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) String action, @RequestParam(required = false) UUID actorUserId,
            @RequestParam(required = false) String resourceType, @RequestParam(required = false) String resourceId,
            @RequestParam(required = false) String outcome, @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit) {
        AuditFilter f = AuditFilter.of(clock, from, to, action, actorUserId, resourceType, resourceId, outcome, tenantId);
        return service.platformList(caller.userId(), f, cursor, limit);
    }

    @GetMapping(value = "/platform/audit-logs/export", produces = "text/csv")
    @PreAuthorize(GovernancePermissions.CAN_READ_PLATFORM_AUDIT)
    @Operation(summary = "Export the platform audit trail as CSV", description = "Like the tenant export, with an optional tenantId." + FILTERS)
    public ResponseEntity<byte[]> platformExport(@RequestParam(required = false) UUID tenantId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) String action, @RequestParam(required = false) UUID actorUserId,
            @RequestParam(required = false) String resourceType, @RequestParam(required = false) String resourceId,
            @RequestParam(required = false) String outcome) {
        AuditFilter f = AuditFilter.of(clock, from, to, action, actorUserId, resourceType, resourceId, outcome, tenantId);
        return csv(service.platformExport(caller.userId(), f));
    }

    private ResponseEntity<byte[]> csv(AuditQueryService.Export export) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"audit-trail.csv\"")
                .header("X-Export-Rows", Integer.toString(export.rows())).header("X-Export-Truncated", Boolean.toString(export.truncated()))
                .header(HttpHeaders.CACHE_CONTROL, "no-store").body(export.csv());
    }
}
