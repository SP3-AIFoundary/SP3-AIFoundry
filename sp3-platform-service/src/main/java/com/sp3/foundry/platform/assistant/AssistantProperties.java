package com.sp3.foundry.platform.assistant;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of assistants (EPIC-08, decision H-12). Optional.
 *
 * @param maxPerTenant the most assistants a tenant may have that are not archived (default 50)
 */
@ConfigurationProperties(prefix = "sp3.assistants")
public record AssistantProperties(Integer maxPerTenant) {

    public AssistantProperties {
        maxPerTenant = maxPerTenant == null ? 50 : maxPerTenant;
        if (maxPerTenant < 1 || maxPerTenant > 10_000) {
            throw new IllegalArgumentException("sp3.assistants.max-per-tenant must be between 1 and 10000");
        }
    }
}
