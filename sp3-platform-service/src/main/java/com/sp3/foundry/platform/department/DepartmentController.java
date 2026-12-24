package com.sp3.foundry.platform.department;

import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.department.DepartmentDtos.DepartmentDetailResponse;
import com.sp3.foundry.platform.department.DepartmentDtos.DepartmentRequest;
import com.sp3.foundry.platform.department.DepartmentDtos.DepartmentResponse;
import com.sp3.foundry.platform.department.DepartmentDtos.MembersRequest;
import com.sp3.foundry.platform.identity.admin.CallerContext;
import com.sp3.foundry.platform.identity.admin.IdentityPermissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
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
 * Departments of the caller's own tenant (EPIC-07). There is no tenant parameter: the tenant is the one in the verified token.
 * Reading needs TENANT_USER_READ or TENANT_USER_MANAGE; changing needs TENANT_USER_MANAGE (no new permission, decision G-01).
 */
@RestController
@RequestMapping("/api/v1/departments")
@Tag(name = "Departments", description = "Groups of users that documents can be restricted to (EPIC-07)")
@SecurityRequirement(name = "bearerAuth")
public class DepartmentController {

    private static final String IF_MATCH_NOTE = " Requires the If-Match header with the ETag from the last read; 409 DEPARTMENT_VERSION_CONFLICT if it is stale.";

    private final DepartmentService service;
    private final CallerContext caller;

    public DepartmentController(DepartmentService service, CallerContext caller) {
        this.service = service;
        this.caller = caller;
    }

    @GetMapping
    @PreAuthorize(IdentityPermissions.CAN_READ_TENANT_USERS)
    @Operation(summary = "List departments", description = "Filter q (name contains, not case-sensitive). Sorted by name. Page size 1..100.")
    public PageResponse<DepartmentResponse> list(@RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.list(caller.userId(), caller.requireTenantId(), q, page, size);
    }

    @PostMapping
    @PreAuthorize(IdentityPermissions.CAN_MANAGE_TENANT_USERS)
    @Operation(summary = "Create a department", description = "Name 1..100 characters, unique in the tenant ignoring case (409 DEPARTMENT_NAME_CONFLICT). Description optional, at most 500.")
    public ResponseEntity<DepartmentDetailResponse> create(@RequestBody DepartmentRequest body) {
        DepartmentDetailResponse created = service.create(caller.userId(), caller.requireTenantId(), body.name(), body.description());
        return ResponseEntity.created(URI.create("/api/v1/departments/" + created.department().departmentId()))
                .eTag(DepartmentIfMatch.etag(created.department().version())).body(created);
    }

    @GetMapping("/{id}")
    @PreAuthorize(IdentityPermissions.CAN_READ_TENANT_USERS)
    @Operation(summary = "Get one department with its members",
            description = "404 DEPARTMENT_NOT_FOUND for unknown ids and ids of other tenants alike. The ETag is the version to send as If-Match.")
    public ResponseEntity<DepartmentDetailResponse> get(@PathVariable UUID id) {
        return ok(service.get(caller.userId(), caller.requireTenantId(), id));
    }

    @PutMapping("/{id}")
    @PreAuthorize(IdentityPermissions.CAN_MANAGE_TENANT_USERS)
    @Operation(summary = "Rename or describe a department", description = "Replaces name and description." + IF_MATCH_NOTE)
    public ResponseEntity<DepartmentDetailResponse> update(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody DepartmentRequest body) {
        long version = DepartmentIfMatch.parse(ifMatch);
        return ok(service.update(caller.userId(), caller.requireTenantId(), id, version, body.name(), body.description()));
    }

    @PutMapping("/{id}/members")
    @PreAuthorize(IdentityPermissions.CAN_MANAGE_TENANT_USERS)
    @Operation(summary = "Replace the members of a department",
            description = "The list is replaced as a whole (at most 1000 distinct users, each an active or invited member of this tenant; 400 VALIDATION_FAILED otherwise). "
                    + "Takes effect at once for who may read restricted documents." + IF_MATCH_NOTE)
    public ResponseEntity<DepartmentDetailResponse> setMembers(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody MembersRequest body) {
        long version = DepartmentIfMatch.parse(ifMatch);
        return ok(service.setMembers(caller.userId(), caller.requireTenantId(), id, version, body == null ? null : body.userIds()));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(IdentityPermissions.CAN_MANAGE_TENANT_USERS)
    @Operation(summary = "Delete a department",
            description = "Its memberships are removed with it. 409 DEPARTMENT_IN_USE while the access list of any document or assistant names it." + IF_MATCH_NOTE)
    public ResponseEntity<Void> delete(@PathVariable UUID id, @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        service.delete(caller.userId(), caller.requireTenantId(), id, DepartmentIfMatch.parse(ifMatch));
        return ResponseEntity.noContent().build();
    }

    private static ResponseEntity<DepartmentDetailResponse> ok(DepartmentDetailResponse body) {
        return ResponseEntity.ok().eTag(DepartmentIfMatch.etag(body.department().version())).body(body);
    }
}
