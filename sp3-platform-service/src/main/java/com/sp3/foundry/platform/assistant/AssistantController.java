package com.sp3.foundry.platform.assistant;

import com.sp3.foundry.platform.assistant.AssistantDtos.AccessRequest;
import com.sp3.foundry.platform.assistant.AssistantDtos.AccessResponse;
import com.sp3.foundry.platform.assistant.AssistantDtos.AssistantDetail;
import com.sp3.foundry.platform.assistant.AssistantDtos.AssistantSummary;
import com.sp3.foundry.platform.assistant.AssistantDtos.AvailableAssistant;
import com.sp3.foundry.platform.assistant.AssistantDtos.CreateAssistantRequest;
import com.sp3.foundry.platform.assistant.AssistantDtos.PlaygroundRequest;
import com.sp3.foundry.platform.assistant.AssistantDtos.PlaygroundResponse;
import com.sp3.foundry.platform.assistant.AssistantDtos.UpdateAssistantRequest;
import com.sp3.foundry.platform.assistant.AssistantDtos.VersionResponse;
import com.sp3.foundry.platform.assistant.AssistantDtos.VersionSummary;
import com.sp3.foundry.platform.common.api.ApiError;
import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.identity.admin.CallerContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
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
 * Assistants of the caller's own tenant (EPIC-08). There is deliberately no tenant parameter: the tenant is the one in the
 * verified token, so a caller cannot address another tenant by any request value.
 */
@RestController
@RequestMapping("/api/v1/assistants")
@Tag(name = "Assistants", description = "Configure, publish and share the assistants of the signed-in user's tenant (EPIC-08)")
@SecurityRequirement(name = "bearerAuth")
public class AssistantController {

    private static final String IF_MATCH_NOTE = " Requires the If-Match header with the ETag from the last read; 409 ASSISTANT_VERSION_CONFLICT if it is stale.";

    private final AssistantService service;
    private final AssistantAccessService access;
    private final AssistantPlaygroundService playground;
    private final CallerContext caller;

    public AssistantController(AssistantService service, AssistantAccessService access, AssistantPlaygroundService playground,
                               CallerContext caller) {
        this.service = service;
        this.access = access;
        this.playground = playground;
        this.caller = caller;
    }

    @GetMapping
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "List the assistants of the own tenant",
            description = "Filters: status (OPEN = draft and published, the default; or DRAFT, PUBLISHED, ARCHIVED, ALL) and q (name contains, not case-sensitive). "
                    + "Sorted by name. Page size 1..100. needsAttention is true when the live version can no longer work.")
    public PageResponse<AssistantSummary> list(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.list(caller.userId(), caller.requireTenantId(), status, q, page, size);
    }

    @GetMapping("/available")
    @PreAuthorize(AssistantPermissions.CAN_USE)
    @Operation(summary = "The assistants the caller may use",
            description = "Published assistants that are open to everybody or that list one of the caller's roles or departments. Archived and draft-only assistants never appear. "
                    + "ready=false means the live version needs attention and chat will refuse it. Only names and descriptions are returned, never the configuration.")
    public List<AvailableAssistant> available() {
        return service.available(caller.userId(), caller.requireTenantId());
    }

    @GetMapping("/access-options")
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "The roles that can be named in an access policy",
            description = "Tenant roles with the ids that PUT /assistants/{id}/access needs. Departments come from GET /api/v1/departments.")
    public List<AssistantDtos.RoleOption> accessOptions() {
        return access.roleOptions();
    }

    @GetMapping("/{id}")
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "Get one assistant with its live version and its draft",
            description = "404 ASSISTANT_NOT_FOUND for unknown ids and for ids of other tenants alike. draftIssues lists what still blocks publishing; "
                    + "publishedIssues lists what is wrong with the live version now. The ETag is the version to send as If-Match on changes.")
    public ResponseEntity<AssistantDetail> get(@PathVariable UUID id) {
        return ok(service.get(caller.userId(), caller.requireTenantId(), id));
    }

    @PostMapping
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "Create an assistant",
            description = "Name 1..100 characters, description up to 500. The assistant starts as an empty draft that is open to everybody once published. "
                    + "409 ASSISTANT_NAME_CONFLICT if the name is taken (ignoring case, archived assistants included); 409 ASSISTANT_LIMIT_REACHED at the tenant's limit.")
    @ApiResponse(responseCode = "409", description = "Name taken, limit reached or tenant not active", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<AssistantDetail> create(@RequestBody CreateAssistantRequest request) {
        AssistantDetail body = service.create(caller.userId(), caller.requireTenantId(),
                request == null ? null : request.name(), request == null ? null : request.description());
        return ResponseEntity.created(URI.create("/api/v1/assistants/" + body.summary().assistantId()))
                .eTag(AssistantIfMatch.etag(body.summary().version())).body(body);
    }

    @PutMapping("/{id}")
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "Change the name, the description and the draft",
            description = "Replaces name, description and the whole editable draft; left-out fields are cleared (retrievalLimit returns to 8). "
                    + "For a published assistant the draft is created from the live version first; the live version never changes until it is published again. "
                    + "A draft may be incomplete. Nothing happens when the request changes nothing. 400 VALIDATION_FAILED for bad values, an unusable chat model or knowledge bases of other tenants or archived ones; "
                    + "409 ASSISTANT_ARCHIVED for archived assistants." + IF_MATCH_NOTE)
    public ResponseEntity<AssistantDetail> update(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody UpdateAssistantRequest request) {
        return ok(service.update(caller.userId(), caller.requireTenantId(), id, AssistantIfMatch.parse(ifMatch), request));
    }

    @PostMapping("/{id}/publish")
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "Publish the draft",
            description = "Makes the draft the live version and keeps the old live version as history. Needs instructions, a usable chat model and 1..10 active knowledge bases with one common embedding model; "
                    + "otherwise 409 ASSISTANT_NOT_READY with every blocker in details. 409 ASSISTANT_NO_DRAFT when there is nothing to publish. Who may use the assistant is not part of publishing: see /access." + IF_MATCH_NOTE)
    public ResponseEntity<AssistantDetail> publish(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return ok(service.publish(caller.userId(), caller.requireTenantId(), id, AssistantIfMatch.parse(ifMatch)));
    }

    @PostMapping("/{id}/archive")
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "Archive an assistant",
            description = "Reversible; nothing is deleted and nobody can use it while it is archived. 409 ASSISTANT_ALREADY_ARCHIVED if it already is." + IF_MATCH_NOTE)
    public ResponseEntity<AssistantDetail> archive(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return ok(service.archive(caller.userId(), caller.requireTenantId(), id, AssistantIfMatch.parse(ifMatch)));
    }

    @PostMapping("/{id}/restore")
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "Restore an archived assistant",
            description = "Returns it to the state it had before (draft or published). 409 ASSISTANT_NOT_ARCHIVED if it is not archived." + IF_MATCH_NOTE)
    public ResponseEntity<AssistantDetail> restore(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return ok(service.restore(caller.userId(), caller.requireTenantId(), id, AssistantIfMatch.parse(ifMatch)));
    }

    @GetMapping("/{id}/versions")
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "The versions of an assistant, newest first")
    public List<VersionSummary> versions(@PathVariable UUID id) {
        return service.versions(caller.userId(), caller.requireTenantId(), id);
    }

    @GetMapping("/{id}/versions/{number}")
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "One version with its full configuration", description = "404 ASSISTANT_VERSION_NOT_FOUND for an unknown number.")
    public VersionResponse version(@PathVariable UUID id, @PathVariable int number) {
        return service.versionDetail(caller.userId(), caller.requireTenantId(), id, number);
    }

    @PostMapping("/{id}/versions/{number}/copy-to-draft")
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "Make an earlier version the draft again",
            description = "Replaces the draft (if any) with a copy of the chosen published or superseded version; the live version is untouched until the draft is published. "
                    + "409 ASSISTANT_VERSION_IS_DRAFT when the chosen version is the draft." + IF_MATCH_NOTE)
    public ResponseEntity<AssistantDetail> copyToDraft(@PathVariable UUID id, @PathVariable int number,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return ok(service.copyToDraft(caller.userId(), caller.requireTenantId(), id, AssistantIfMatch.parse(ifMatch), number));
    }

    @GetMapping("/{id}/access")
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "Who may use this assistant",
            description = "mode ALL: every member of the tenant who may use assistants. mode RESTRICTED: only members with one of the listed roles or in one of the listed departments. "
                    + "The ETag is the assistant version to send as If-Match when changing it.")
    public ResponseEntity<AccessResponse> getAccess(@PathVariable UUID id) {
        AccessResponse body = access.get(caller.userId(), caller.requireTenantId(), id);
        return ResponseEntity.ok().eTag(AssistantIfMatch.etag(body.version())).body(body);
    }

    @PutMapping("/{id}/access")
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "Replace who may use this assistant",
            description = "The list is replaced as a whole. ALL needs no principals; RESTRICTED needs 1..50 tenant roles and/or departments of this tenant (400 VALIDATION_FAILED otherwise). "
                    + "Takes effect at once and does not create a new version. Owners and admins get no automatic use of a restricted assistant." + IF_MATCH_NOTE)
    public ResponseEntity<AccessResponse> putAccess(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody AccessRequest body) {
        AccessResponse response = access.replace(caller.userId(), caller.requireTenantId(), id, AssistantIfMatch.parse(ifMatch), body);
        return ResponseEntity.ok().eTag(AssistantIfMatch.etag(response.version())).body(response);
    }

    @PostMapping("/{id}/playground/search")
    @PreAuthorize(AssistantPermissions.CAN_MANAGE)
    @Operation(summary = "Try a question against an assistant's knowledge",
            description = "Runs the permission-aware retrieval as the caller with the knowledge bases, retrieval limit and minimum similarity of the draft (default) or of the live version (source=PUBLISHED). "
                    + "No model answers yet: this shows what an answer would be based on. sufficient=false means that a chat would say abstainMessage (null: the platform default text). "
                    + "Errors: 409 ASSISTANT_NO_DRAFT, ASSISTANT_NOT_PUBLISHED, ASSISTANT_HAS_NO_KNOWLEDGE_BASES, ASSISTANT_ARCHIVED and the retrieval errors of EPIC-07. The question is sent to the embedding provider and is never logged.")
    public PlaygroundResponse playgroundSearch(@PathVariable UUID id, @RequestBody PlaygroundRequest body) {
        return playground.search(caller.userId(), caller.requireTenantId(), id, body);
    }

    private static ResponseEntity<AssistantDetail> ok(AssistantDetail body) {
        return ResponseEntity.ok().eTag(AssistantIfMatch.etag(body.summary().version())).body(body);
    }
}
