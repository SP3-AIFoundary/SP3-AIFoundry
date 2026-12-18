package com.sp3.foundry.platform.aimodel;

import com.sp3.foundry.platform.aimodel.ModelDtos.ConnectionTestResponse;
import com.sp3.foundry.platform.identity.admin.CallerContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Model management")
public class ModelConnectionTestController {

    private final ModelConnectionTestService service;
    private final CallerContext caller;

    public ModelConnectionTestController(ModelConnectionTestService service, CallerContext caller) {
        this.service = service;
        this.caller = caller;
    }

    @PostMapping("/platform/models/{id}/test-connection")
    @PreAuthorize(ModelPermissions.CAN_MANAGE_MODELS)
    @Operation(summary = "Send one tiny test prompt to a model",
            description = "Works before the provider is active, but needs a secret reference. Always answers 200 with ok true or false and a "
                    + "normalised errorCode; the reply text is not returned. Uses a few tokens of the provider account.")
    public ConnectionTestResponse testConnection(@PathVariable UUID id) {
        return service.test(caller.userId(), id);
    }
}
