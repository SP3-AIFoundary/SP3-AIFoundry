package com.sp3.foundry.platform.tenant.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Partial update. Omitted (null) fields are left unchanged; an empty description clears it.
 * The slug is immutable: sending it is rejected as an unknown field (fail-on-unknown-properties).
 */
public record UpdateTenantRequest(
        @Size(max = 200) String name,
        @Size(max = 2000) String description,
        @Size(max = 320)
        @Pattern(regexp = "^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$", message = "Must be a valid e-mail address.")
        String ownerContactEmail) {}
