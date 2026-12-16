package com.sp3.foundry.platform.tenant;

import com.sp3.foundry.platform.common.api.ApiError;
import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.security.ActorResolver;
import com.sp3.foundry.platform.security.Permissions;
import com.sp3.foundry.platform.tenant.dto.ChangeTenantStatusRequest;
import com.sp3.foundry.platform.tenant.dto.CreateTenantRequest;
import com.sp3.foundry.platform.tenant.dto.TenantResponse;
import com.sp3.foundry.platform.tenant.dto.UpdateTenantRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tenants")
@Tag(name = "Tenants", description = "Platform-administrator tenant onboarding and lifecycle management (EPIC-01)")
@SecurityRequirement(name = "bearerAuth")
public class TenantController {

    private static final Pattern IF_MATCH = Pattern.compile("^(?:W/)?\"?(\\d{1,18})\"?$");

    private final TenantService service;
    private final TenantStatusPolicy policy;
    private final ActorResolver actors;

    public TenantController(TenantService service, TenantStatusPolicy policy, ActorResolver actors) {
        this.service = service;
        this.policy = policy;
        this.actors = actors;
    }

    @PostMapping
    @PreAuthorize(Permissions.CAN_MANAGE)
    @Operation(summary = "Create a tenant",
            description = "Creates a tenant in PENDING status. Requires PLATFORM_TENANT_MANAGE.")
    @ApiResponse(responseCode = "201", description = "Tenant created")
    @ApiResponse(responseCode = "400", description = "Validation failed", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "401", description = "Not authenticated", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "403", description = "Missing permission", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "TENANT_SLUG_CONFLICT", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<TenantResponse> create(@Valid @RequestBody CreateTenantRequest request) {
        UUID actor = actors.requireActorId();
        Tenant tenant = service.create(request.name(), request.slug(), request.description(),
                request.ownerContactEmail(), actor);
        return ResponseEntity
                .created(URI.create("/api/v1/tenants/" + tenant.getId()))
                .eTag(etag(tenant))
                .body(TenantResponse.from(tenant, policy));
    }

    @GetMapping
    @PreAuthorize(Permissions.CAN_READ)
    @Operation(summary = "List tenants",
            description = "Paginated, filterable list. Sort format: field,asc|desc (repeatable). "
                    + "Sortable: name, slug, status, createdAt, updatedAt. Default: createdAt,desc. Max size 100. "
                    + "Requires PLATFORM_TENANT_READ or PLATFORM_TENANT_MANAGE.")
    @Parameter(name = "sort", in = ParameterIn.QUERY, array = @ArraySchema(schema = @Schema(type = "string")),
            description = "field,asc|desc; repeat the parameter for several fields")
    public PageResponse<TenantResponse> list(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) TenantStatus status,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Instant createdFrom,
            @RequestParam(required = false) Instant createdTo,
            HttpServletRequest request) {
        // Read the raw values: binding a List<String> would split "slug,asc" at the comma into two sort fields.
        String[] raw = request.getParameterValues("sort");
        List<String> sort = raw == null ? null : List.of(raw);
        TenantListQuery query = TenantListQuery.of(page, size, sort, status, q, createdFrom, createdTo);
        return PageResponse.from(service.list(query), t -> TenantResponse.from(t, policy));
    }

    @GetMapping("/{id}")
    @PreAuthorize(Permissions.CAN_READ)
    @Operation(summary = "Get a tenant",
            description = "Returns 404 for an unknown ID. The response carries an ETag to use as If-Match on updates.")
    public ResponseEntity<TenantResponse> get(@PathVariable UUID id) {
        Tenant tenant = service.get(id);
        return ResponseEntity.ok().eTag(etag(tenant)).body(TenantResponse.from(tenant, policy));
    }

    @PatchMapping("/{id}")
    @PreAuthorize(Permissions.CAN_MANAGE)
    @Operation(summary = "Update tenant name, description or owner contact",
            description = "Slug is immutable. Requires the If-Match header (the tenant's ETag/version).")
    @ApiResponse(responseCode = "409", description = "TENANT_VERSION_CONFLICT or TENANT_CLOSED")
    @ApiResponse(responseCode = "428", description = "If-Match header missing")
    public ResponseEntity<TenantResponse> update(
            @PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody UpdateTenantRequest request) {
        UUID actor = actors.requireActorId();
        long version = parseIfMatch(ifMatch);
        Tenant tenant = service.updateDetails(id, request.name(), request.description(),
                request.ownerContactEmail(), version, actor);
        return ResponseEntity.ok().eTag(etag(tenant)).body(TenantResponse.from(tenant, policy));
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize(Permissions.CAN_MANAGE)
    @Operation(summary = "Change tenant lifecycle status",
            description = "Allowed: PENDING to ACTIVE/CLOSED; ACTIVE to SUSPENDED/CLOSED; SUSPENDED to ACTIVE/CLOSED. "
                    + "CLOSED is terminal. A reason is required for SUSPENDED and CLOSED. Requires If-Match.")
    @ApiResponse(responseCode = "409", description = "INVALID_TENANT_TRANSITION or TENANT_VERSION_CONFLICT")
    @ApiResponse(responseCode = "428", description = "If-Match header missing")
    public ResponseEntity<TenantResponse> changeStatus(
            @PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody ChangeTenantStatusRequest request) {
        UUID actor = actors.requireActorId();
        long version = parseIfMatch(ifMatch);
        Tenant tenant = service.changeStatus(id, request.status(), request.reason(), version, actor);
        return ResponseEntity.ok().eTag(etag(tenant)).body(TenantResponse.from(tenant, policy));
    }

    private static String etag(Tenant tenant) {
        return "\"" + tenant.getVersion() + "\"";
    }

    private static long parseIfMatch(String header) {
        if (header == null || header.isBlank()) {
            throw ApiException.preconditionRequired("IF_MATCH_REQUIRED",
                    "The If-Match header with the tenant's current ETag is required.");
        }
        Matcher m = IF_MATCH.matcher(header.trim());
        if (!m.matches()) {
            throw ApiException.badRequest("INVALID_IF_MATCH", "The If-Match header is not a valid tenant ETag.", List.of());
        }
        return Long.parseLong(m.group(1));
    }
}
