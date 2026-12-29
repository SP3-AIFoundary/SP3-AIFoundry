package com.sp3.foundry.platform.subscription;

import com.sp3.foundry.platform.identity.admin.CallerContext;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.AssignRequest;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.PlanRequest;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.PlanResponse;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.PlanUpdateRequest;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.SubscriptionView;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.TenantSubscriptionResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Plans and subscriptions (EPIC-10). The tenant's own view has no tenant parameter: the tenant is the one in the verified token.
 * The platform side addresses a tenant by path and is open only to platform administrators who hold PLATFORM_PLAN_MANAGE.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Plans and subscription", description = "Subscription plans, the plan of each tenant, and the tenant's own plan and limits (EPIC-10)")
@SecurityRequirement(name = "bearerAuth")
public class SubscriptionController {

    private static final String IF_MATCH_NOTE = " Requires the If-Match header with the ETag from the last read; 409 SUBSCRIPTION_VERSION_CONFLICT if it is stale.";

    private final SubscriptionService subscriptions;
    private final PlanService plans;
    private final CallerContext caller;

    public SubscriptionController(SubscriptionService subscriptions, PlanService plans, CallerContext caller) {
        this.subscriptions = subscriptions;
        this.plans = plans;
        this.caller = caller;
    }

    @GetMapping("/subscription")
    @PreAuthorize(SubscriptionPermissions.CAN_READ_SUBSCRIPTION)
    @Operation(summary = "The own tenant's plan, limits and current use",
            description = "Every limit with its number (null = unlimited), how much is used, the percentage and a level: NONE, OK, WARNING (from 80 %) or REACHED. "
                    + "A tenant without a subscription is shown on the DEFAULT plan (fallback = true). Tokens are those the providers reported.")
    public SubscriptionView mySubscription() {
        return subscriptions.view(caller.userId(), caller.requireTenantId());
    }

    @GetMapping("/platform/plans")
    @PreAuthorize(SubscriptionPermissions.CAN_MANAGE_PLANS)
    @Operation(summary = "List the plans", description = "Optional filter status=ACTIVE|RETIRED|ALL (default ALL). Each plan shows how many tenants are on it.")
    public List<PlanResponse> listPlans(@RequestParam(required = false) String status) {
        return plans.list(caller.userId(), status);
    }

    @PostMapping("/platform/plans")
    @PreAuthorize(SubscriptionPermissions.CAN_MANAGE_PLANS)
    @Operation(summary = "Create a plan",
            description = "limits holds only the known keys: max_users, max_knowledge_bases, max_assistants, max_documents, max_storage_bytes, monthly_input_tokens, "
                    + "monthly_output_tokens, monthly_embedding_tokens, requests_per_minute_per_user (whole numbers from 0) and overage_policy (BLOCK or ALLOW). "
                    + "A key left out means no limit from the plan. 409 PLAN_CODE_EXISTS.")
    public ResponseEntity<PlanResponse> createPlan(@RequestBody PlanRequest request) {
        PlanResponse body = plans.create(caller.userId(), request);
        return ResponseEntity.created(URI.create("/api/v1/platform/plans/" + body.id())).eTag(SubscriptionIfMatch.etag(body.version())).body(body);
    }

    @GetMapping("/platform/plans/{id}")
    @PreAuthorize(SubscriptionPermissions.CAN_MANAGE_PLANS)
    @Operation(summary = "Get a plan", description = "The ETag is the version to send as If-Match on changes.")
    public ResponseEntity<PlanResponse> plan(@PathVariable UUID id) {
        PlanResponse body = plans.get(caller.userId(), id);
        return ResponseEntity.ok().eTag(SubscriptionIfMatch.etag(body.version())).body(body);
    }

    @PutMapping("/platform/plans/{id}")
    @PreAuthorize(SubscriptionPermissions.CAN_MANAGE_PLANS)
    @Operation(summary = "Change or retire a plan",
            description = "Omitted fields stay; limits, when given, replaces the whole limit object. The code never changes. Retiring needs status RETIRED and fails with 409 PLAN_IN_USE "
                    + "while tenants are on the plan, and 409 DEFAULT_PLAN_PROTECTED for DEFAULT." + IF_MATCH_NOTE)
    public ResponseEntity<PlanResponse> updatePlan(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody PlanUpdateRequest request) {
        PlanResponse body = plans.update(caller.userId(), id, SubscriptionIfMatch.parse(ifMatch), request);
        return ResponseEntity.ok().eTag(SubscriptionIfMatch.etag(body.version())).body(body);
    }

    @GetMapping("/platform/tenants/{tenantId}/subscription")
    @PreAuthorize(SubscriptionPermissions.CAN_MANAGE_PLANS)
    @Operation(summary = "The plan of a tenant", description = "fallback = true when the tenant has no subscription yet and is treated as being on DEFAULT (no ETag then).")
    public ResponseEntity<TenantSubscriptionResponse> tenantSubscription(@PathVariable UUID tenantId) {
        return respond(plans.subscriptionOf(caller.userId(), tenantId));
    }

    @PutMapping("/platform/tenants/{tenantId}/subscription")
    @PreAuthorize(SubscriptionPermissions.CAN_MANAGE_PLANS)
    @Operation(summary = "Put a tenant on a plan or change its plan, status or limit overrides",
            description = "status TRIAL, ACTIVE (default) or SUSPENDED (pauses uploads and model use). limitOverrides replace the plan's value for this tenant only. "
                    + "If-Match is required when the tenant already has a subscription (fallback = false); 409 PLAN_RETIRED for a retired plan." + IF_MATCH_NOTE)
    public ResponseEntity<TenantSubscriptionResponse> assign(@PathVariable UUID tenantId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody AssignRequest request) {
        return respond(plans.assign(caller.userId(), tenantId, SubscriptionIfMatch.parseOptional(ifMatch), request));
    }

    private static ResponseEntity<TenantSubscriptionResponse> respond(TenantSubscriptionResponse body) {
        ResponseEntity.BodyBuilder ok = ResponseEntity.ok();
        if (body.version() != null) {
            ok.eTag(SubscriptionIfMatch.etag(body.version()));
        }
        return ok.body(body);
    }
}
