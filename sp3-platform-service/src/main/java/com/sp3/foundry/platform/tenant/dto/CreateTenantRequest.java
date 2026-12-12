package com.sp3.foundry.platform.tenant.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * The tenant ID, status, actor and timestamps are never accepted from the client; they are assigned by the server.
 */
public record CreateTenantRequest(
        @NotBlank @Size(max = 200) String name,
        @NotBlank
        @Size(min = 3, max = 63)
        @Pattern(regexp = "^[a-z0-9]+(-[a-z0-9]+)*$",
                message = "Use lowercase letters, digits and single hyphens; do not start or end with a hyphen.")
        String slug,
        @Size(max = 2000) String description,
        @NotBlank
        @Size(max = 320)
        @Pattern(regexp = "^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$", message = "Must be a valid e-mail address.")
        String ownerContactEmail) {}
