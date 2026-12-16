package com.sp3.foundry.platform.aimodel;

import com.sp3.foundry.platform.aimodel.ModelDtos.ApprovalRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.CreateModelRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.CreateProviderRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.ModelResponse;
import com.sp3.foundry.platform.aimodel.ModelDtos.PriceRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.ProviderResponse;
import com.sp3.foundry.platform.aimodel.ModelDtos.SecretReferenceRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.SetTenantAccessRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.StatusRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.TenantAccessResponse;
import com.sp3.foundry.platform.aimodel.ModelDtos.UpdateModelRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.UpdateProviderRequest;
import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.identity.admin.CallerContext;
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
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Platform-administrator side of model management (EPIC-03): providers, secret references, catalogue, tenant access. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Model management", description = "AI providers, model catalogue and tenant model access (EPIC-03)")
@SecurityRequirement(name = "bearerAuth")
public class ModelAdminController {

    private static final String IF_MATCH_NOTE = " Requires the If-Match header with the ETag from the last read.";

    private final ModelRegistryService service;
    private final CallerContext caller;

    public ModelAdminController(ModelRegistryService service, CallerContext caller) {
        this.service = service;
        this.caller = caller;
    }

    // ---- providers -------------------------------------------------------------------------------------------------

    @GetMapping("/platform/model-providers")
    @PreAuthorize(ModelPermissions.CAN_READ_MODELS)
    @Operation(summary = "List AI providers")
    public List<ProviderResponse> providers() {
        return service.listProviders(caller.userId());
    }

    @PostMapping("/platform/model-providers")
    @PreAuthorize(ModelPermissions.CAN_MANAGE_MODELS)
    @Operation(summary = "Register an AI provider",
            description = "Created DISABLED. It cannot be activated until its approval is recorded and a secret reference is set.")
    public ResponseEntity<ProviderResponse> createProvider(@RequestBody CreateProviderRequest request) {
        ProviderResponse body = service.createProvider(caller.userId(), request);
        return ResponseEntity.created(URI.create("/api/v1/platform/model-providers/" + body.providerId()))
                .eTag(IfMatchHeader.etag(body.version())).body(body);
    }

    @GetMapping("/platform/model-providers/{id}")
    @PreAuthorize(ModelPermissions.CAN_READ_MODELS)
    @Operation(summary = "Get a provider", description = "The ETag is the version to send as If-Match on changes.")
    public ResponseEntity<ProviderResponse> provider(@PathVariable UUID id) {
        ProviderResponse body = service.getProvider(caller.userId(), id);
        return ResponseEntity.ok().eTag(IfMatchHeader.etag(body.version())).body(body);
    }

    @PatchMapping("/platform/model-providers/{id}")
    @PreAuthorize(ModelPermissions.CAN_MANAGE_MODELS)
    @Operation(summary = "Change a provider's name or resilience settings", description = "Omitted fields are unchanged." + IF_MATCH_NOTE)
    public ResponseEntity<ProviderResponse> updateProvider(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody UpdateProviderRequest request) {
        return provider(service.updateProvider(caller.userId(), id, IfMatchHeader.parse(ifMatch), request));
    }

    @PostMapping("/platform/model-providers/{id}/approval")
    @PreAuthorize(ModelPermissions.CAN_MANAGE_MODELS)
    @Operation(summary = "Record that the provider's terms, data residency and retention were reviewed",
            description = "Stores who approved and when. The legal review itself happens outside the platform." + IF_MATCH_NOTE)
    public ResponseEntity<ProviderResponse> approve(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody(required = false) ApprovalRequest request) {
        return provider(service.approveProvider(caller.userId(), id, IfMatchHeader.parse(ifMatch), request));
    }

    @PatchMapping("/platform/model-providers/{id}/status")
    @PreAuthorize(ModelPermissions.CAN_MANAGE_MODELS)
    @Operation(summary = "Activate or disable a provider",
            description = "409 PROVIDER_NOT_APPROVED or PROVIDER_SECRET_MISSING when activating too early." + IF_MATCH_NOTE)
    public ResponseEntity<ProviderResponse> setProviderStatus(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody StatusRequest request) {
        return provider(service.setProviderStatus(caller.userId(), id, IfMatchHeader.parse(ifMatch), request.status()));
    }

    @PutMapping("/platform/model-providers/{id}/secret-reference")
    @PreAuthorize(ModelPermissions.CAN_MANAGE_MODELS)
    @Operation(summary = "Set the name of the secret that holds the provider credential",
            description = "Accepts a Secret Manager resource name (or env:NAME in local development) and never a secret value. "
                    + "The credential itself is stored in the secrets manager and is never returned by any API." + IF_MATCH_NOTE)
    public ResponseEntity<ProviderResponse> setSecretReference(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody SecretReferenceRequest request) {
        return provider(service.setSecretReference(caller.userId(), id, IfMatchHeader.parse(ifMatch), request.secretReference()));
    }

    private ResponseEntity<ProviderResponse> provider(ProviderResponse body) {
        return ResponseEntity.ok().eTag(IfMatchHeader.etag(body.version())).body(body);
    }

    // ---- catalogue -------------------------------------------------------------------------------------------------

    @GetMapping("/platform/models")
    @PreAuthorize(ModelPermissions.CAN_READ_MODELS)
    @Operation(summary = "List catalogue models", description = "Filters: providerId, status (ACTIVE|DISABLED), purpose (CHAT|EMBEDDING), q (name or code).")
    public PageResponse<ModelResponse> models(
            @RequestParam(required = false) UUID providerId, @RequestParam(required = false) String status,
            @RequestParam(required = false) String purpose, @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.listModels(caller.userId(), providerId, status, purpose, q, page, size);
    }

    @PostMapping("/platform/models")
    @PreAuthorize(ModelPermissions.CAN_MANAGE_MODELS)
    @Operation(summary = "Add a model to the catalogue",
            description = "Created DISABLED. The provider, model code, chat and embedding flags and embedding size cannot be changed later: add a new entry instead.")
    public ResponseEntity<ModelResponse> createModel(@RequestBody CreateModelRequest request) {
        ModelResponse body = service.createModel(caller.userId(), request);
        return ResponseEntity.created(URI.create("/api/v1/platform/models/" + body.modelId()))
                .eTag(IfMatchHeader.etag(body.version())).body(body);
    }

    @GetMapping("/platform/models/{id}")
    @PreAuthorize(ModelPermissions.CAN_READ_MODELS)
    @Operation(summary = "Get a catalogue model")
    public ResponseEntity<ModelResponse> model(@PathVariable UUID id) {
        return model(service.getModel(caller.userId(), id));
    }

    @PatchMapping("/platform/models/{id}")
    @PreAuthorize(ModelPermissions.CAN_MANAGE_MODELS)
    @Operation(summary = "Change a model's display name, limits, streaming or structured-output flags or notes",
            description = "Omitted fields are unchanged." + IF_MATCH_NOTE)
    public ResponseEntity<ModelResponse> updateModel(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody UpdateModelRequest request) {
        return model(service.updateModel(caller.userId(), id, IfMatchHeader.parse(ifMatch), request));
    }

    @PutMapping("/platform/models/{id}/price")
    @PreAuthorize(ModelPermissions.CAN_MANAGE_MODELS)
    @Operation(summary = "Replace the price estimate of a model",
            description = "Prices are estimates entered by an administrator (decision B-08), with a currency and the date they were checked. "
                    + "All fields empty clears them." + IF_MATCH_NOTE)
    public ResponseEntity<ModelResponse> setPrice(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody PriceRequest request) {
        return model(service.setModelPrice(caller.userId(), id, IfMatchHeader.parse(ifMatch), request));
    }

    @PatchMapping("/platform/models/{id}/status")
    @PreAuthorize(ModelPermissions.CAN_MANAGE_MODELS)
    @Operation(summary = "Activate or disable a model", description = IF_MATCH_NOTE)
    public ResponseEntity<ModelResponse> setModelStatus(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody StatusRequest request) {
        return model(service.setModelStatus(caller.userId(), id, IfMatchHeader.parse(ifMatch), request.status()));
    }

    private ResponseEntity<ModelResponse> model(ModelResponse body) {
        return ResponseEntity.ok().eTag(IfMatchHeader.etag(body.version())).body(body);
    }

    // ---- tenant access ---------------------------------------------------------------------------------------------

    @GetMapping("/tenants/{tenantId}/model-access")
    @PreAuthorize(ModelPermissions.CAN_MANAGE_TENANT_MODELS)
    @Operation(summary = "List the models enabled or disabled for a tenant")
    public List<TenantAccessResponse> tenantAccess(@PathVariable UUID tenantId) {
        return service.listTenantAccess(caller.userId(), tenantId);
    }

    @PutMapping("/tenants/{tenantId}/model-access")
    @PreAuthorize(ModelPermissions.CAN_MANAGE_TENANT_MODELS)
    @Operation(summary = "Enable or disable a model for a tenant and purpose",
            description = "A tenant has no model unless one is enabled here. Enabling needs an ACTIVE model of an ACTIVE provider; "
                    + "the model must support the purpose (CHAT or EMBEDDING). Disabling is always allowed.")
    public TenantAccessResponse setTenantAccess(@PathVariable UUID tenantId, @RequestBody SetTenantAccessRequest request) {
        return service.setTenantAccess(caller.userId(), tenantId, request);
    }
}
