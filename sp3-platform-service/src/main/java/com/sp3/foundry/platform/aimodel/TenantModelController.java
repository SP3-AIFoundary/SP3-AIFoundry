package com.sp3.foundry.platform.aimodel;

import com.sp3.foundry.platform.aimodel.ModelDtos.TenantModelResponse;
import com.sp3.foundry.platform.identity.admin.CallerContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The models the caller's own tenant may use (EPIC-03). The tenant comes only from the verified token. */
@RestController
@RequestMapping("/api/v1/models")
@Tag(name = "Models", description = "Models available to the caller's tenant (EPIC-03)")
@SecurityRequirement(name = "bearerAuth")
public class TenantModelController {

    private final ModelRegistryService service;
    private final CallerContext caller;

    public TenantModelController(ModelRegistryService service, CallerContext caller) {
        this.service = service;
        this.caller = caller;
    }

    @GetMapping
    @PreAuthorize(ModelPermissions.CAN_READ_OWN_TENANT_MODELS)
    @Operation(summary = "List the AI models enabled for your tenant",
            description = "Only models that a platform administrator enabled for the tenant, whose model and provider are ACTIVE. "
                    + "No prices and no credential information are included. Optional filter: purpose=CHAT|EMBEDDING.")
    public List<TenantModelResponse> models(@RequestParam(required = false) String purpose) {
        return service.listForOwnTenant(caller.userId(), caller.requireTenantId(), purpose);
    }
}
