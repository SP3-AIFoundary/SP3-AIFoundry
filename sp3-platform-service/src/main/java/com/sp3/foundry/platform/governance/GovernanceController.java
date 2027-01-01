package com.sp3.foundry.platform.governance;

import com.sp3.foundry.platform.governance.GovernanceDtos.BoundsRequest;
import com.sp3.foundry.platform.governance.GovernanceDtos.BoundsView;
import com.sp3.foundry.platform.governance.GovernanceDtos.LegalHoldRequest;
import com.sp3.foundry.platform.governance.GovernanceDtos.LegalHoldView;
import com.sp3.foundry.platform.governance.GovernanceDtos.RetentionRequest;
import com.sp3.foundry.platform.governance.GovernanceDtos.RetentionView;
import com.sp3.foundry.platform.governance.GovernanceDtos.TenantGovernanceView;
import com.sp3.foundry.platform.identity.admin.CallerContext;
import com.sp3.foundry.platform.subscription.SubscriptionIfMatch;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Retention periods and legal hold (EPIC-11). Tenant endpoints use the tenant of the verified token; platform endpoints name the tenant. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Governance", description = "Retention periods, platform bounds and legal hold (EPIC-11)")
@SecurityRequirement(name = "bearerAuth")
public class GovernanceController {

    private static final String IF_MATCH = " Send the version you read as If-Match (the first time a tenant sets a value no If-Match is needed).";

    private final GovernanceService service;
    private final CallerContext caller;

    public GovernanceController(GovernanceService service, CallerContext caller) {
        this.service = service;
        this.caller = caller;
    }

    @GetMapping("/governance/retention")
    @PreAuthorize(GovernancePermissions.CAN_READ_GOVERNANCE)
    @Operation(summary = "Retention periods of the own tenant and the platform bounds",
            description = "A null period means the data is kept. The ETag is the version for If-Match.")
    public ResponseEntity<RetentionView> retention() {
        return etag(service.retention(caller.userId(), caller.requireTenantId()));
    }

    @PutMapping("/governance/retention")
    @PreAuthorize(GovernancePermissions.CAN_MANAGE_GOVERNANCE)
    @Operation(summary = "Set the retention periods of the own tenant",
            description = "Both fields are required; null keeps the data for ever. Days: 1..36500 within the platform bounds. Old data is deleted by a daily job and never while a legal hold is active." + IF_MATCH)
    public ResponseEntity<RetentionView> setRetention(@RequestBody RetentionRequest body,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return etag(service.setRetention(caller.userId(), caller.requireTenantId(), body, SubscriptionIfMatch.parseOptional(ifMatch)));
    }

    @GetMapping("/governance/legal-hold")
    @PreAuthorize(GovernancePermissions.CAN_READ_GOVERNANCE)
    @Operation(summary = "Legal hold of the own tenant")
    public ResponseEntity<LegalHoldView> legalHold() {
        return etag(service.legalHold(caller.userId(), caller.requireTenantId()));
    }

    @PutMapping("/governance/legal-hold")
    @PreAuthorize(GovernancePermissions.CAN_MANAGE_GOVERNANCE)
    @Operation(summary = "Place or lift the legal hold of the own tenant",
            description = "active=true needs a reason (1..500 characters, never copied to the audit log). 409 LEGAL_HOLD_ALREADY_ACTIVE or LEGAL_HOLD_NOT_ACTIVE." + IF_MATCH)
    public ResponseEntity<LegalHoldView> setLegalHold(@RequestBody LegalHoldRequest body,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return etag(service.setLegalHold(caller.userId(), caller.requireTenantId(), body, SubscriptionIfMatch.parseOptional(ifMatch)));
    }

    @GetMapping("/platform/governance/retention-bounds")
    @PreAuthorize("hasAnyAuthority('" + GovernancePermissions.PLATFORM_GOVERNANCE_MANAGE + "','" + GovernancePermissions.PLATFORM_AUDIT_READ + "')")
    @Operation(summary = "Platform bounds for the retention periods tenants may choose")
    public ResponseEntity<BoundsView> bounds() {
        BoundsView view = service.platformBounds(caller.userId());
        return ResponseEntity.ok().eTag(SubscriptionIfMatch.etag(view.version())).body(view);
    }

    @PutMapping("/platform/governance/retention-bounds")
    @PreAuthorize(GovernancePermissions.CAN_MANAGE_PLATFORM_GOVERNANCE)
    @Operation(summary = "Set the platform bounds",
            description = "Both objects are required; null min or max means no bound. Bounds apply when a tenant sets a period; they never delete or change existing periods. If-Match is required.")
    public ResponseEntity<BoundsView> setBounds(@RequestBody BoundsRequest body,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        BoundsView view = service.setBounds(caller.userId(), body, SubscriptionIfMatch.parseOptional(ifMatch));
        return ResponseEntity.ok().eTag(SubscriptionIfMatch.etag(view.version())).body(view);
    }

    @GetMapping("/platform/tenants/{tenantId}/governance")
    @PreAuthorize("hasAnyAuthority('" + GovernancePermissions.PLATFORM_GOVERNANCE_MANAGE + "','" + GovernancePermissions.PLATFORM_AUDIT_READ + "')")
    @Operation(summary = "Retention periods and legal hold of one tenant")
    public TenantGovernanceView tenantGovernance(@PathVariable UUID tenantId) {
        return service.platformTenantView(caller.userId(), tenantId);
    }

    @PutMapping("/platform/tenants/{tenantId}/legal-hold")
    @PreAuthorize(GovernancePermissions.CAN_MANAGE_PLATFORM_GOVERNANCE)
    @Operation(summary = "Place or lift the legal hold of a tenant", description = "Same rules as the tenant endpoint." + IF_MATCH)
    public ResponseEntity<LegalHoldView> platformSetLegalHold(@PathVariable UUID tenantId, @RequestBody LegalHoldRequest body,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return etag(service.platformSetLegalHold(caller.userId(), tenantId, body, SubscriptionIfMatch.parseOptional(ifMatch)));
    }

    private static ResponseEntity<RetentionView> etag(RetentionView view) {
        return ResponseEntity.ok().eTag(SubscriptionIfMatch.etag(view.version())).body(view);
    }

    private static ResponseEntity<LegalHoldView> etag(LegalHoldView view) {
        return ResponseEntity.ok().eTag(SubscriptionIfMatch.etag(view.version())).body(view);
    }
}
