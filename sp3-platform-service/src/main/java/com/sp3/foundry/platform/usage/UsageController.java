package com.sp3.foundry.platform.usage;

import com.sp3.foundry.platform.identity.admin.CallerContext;
import com.sp3.foundry.platform.subscription.SubscriptionPermissions;
import com.sp3.foundry.platform.usage.UsageDtos.Breakdown;
import com.sp3.foundry.platform.usage.UsageDtos.MyUsage;
import com.sp3.foundry.platform.usage.UsageDtos.Summary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Model usage reports (EPIC-10). Tenant endpoints have no tenant parameter (the tenant is the one in the verified token).
 * Platform endpoints may narrow to one tenant and never show users or content.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Usage", description = "Model usage per tenant, user, assistant, model and period, with estimated cost (EPIC-10)")
@SecurityRequirement(name = "bearerAuth")
public class UsageController {

    private static final String PERIOD = " from and to are dates (yyyy-MM-dd, UTC, both included); default is this month so far; at most 366 days.";

    private final UsageService service;
    private final CallerContext caller;

    public UsageController(UsageService service, CallerContext caller) {
        this.service = service;
        this.caller = caller;
    }

    @GetMapping("/usage/summary")
    @PreAuthorize(SubscriptionPermissions.CAN_READ_USAGE)
    @Operation(summary = "Usage totals of the own tenant", description = "Requests, failures, refusals, tokens and estimated cost per currency." + PERIOD)
    public Summary summary(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return service.summary(caller.userId(), caller.requireTenantId(), from, to);
    }

    @GetMapping("/usage/breakdown")
    @PreAuthorize(SubscriptionPermissions.CAN_READ_USAGE)
    @Operation(summary = "Usage of the own tenant split by day, user, assistant, model or kind",
            description = "by = day (default), user, assistant, model or kind. User rows carry the display name, never an e-mail address." + PERIOD)
    public Breakdown breakdown(@RequestParam(required = false) String by,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return service.breakdown(caller.userId(), caller.requireTenantId(), by, from, to);
    }

    @GetMapping("/usage/me")
    @Operation(summary = "The signed-in person's own usage", description = "Needs no permission beyond signing in; it shows only the caller's own totals." + PERIOD)
    public MyUsage mine(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return service.mine(caller.userId(), caller.requireTenantId(), from, to);
    }

    @GetMapping("/platform/usage/summary")
    @PreAuthorize(SubscriptionPermissions.CAN_READ_PLATFORM_USAGE)
    @Operation(summary = "Usage totals across tenants (or one tenant)", description = "Optional tenantId." + PERIOD)
    public Summary platformSummary(@RequestParam(required = false) UUID tenantId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return service.platformSummary(caller.userId(), tenantId, from, to);
    }

    @GetMapping("/platform/usage/breakdown")
    @PreAuthorize(SubscriptionPermissions.CAN_READ_PLATFORM_USAGE)
    @Operation(summary = "Usage across tenants split by tenant, model, day or kind",
            description = "by = tenant (default), model, day or kind. Optional tenantId. Users and assistants are not shown to the platform." + PERIOD)
    public Breakdown platformBreakdown(@RequestParam(required = false) UUID tenantId, @RequestParam(required = false) String by,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return service.platformBreakdown(caller.userId(), tenantId, by, from, to);
    }
}
