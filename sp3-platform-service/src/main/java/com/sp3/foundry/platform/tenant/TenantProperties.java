package com.sp3.foundry.platform.tenant;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Externalised tenant rules. The reserved-slug list is a PROPOSAL pending business confirmation (D-10). */
@ConfigurationProperties(prefix = "sp3.tenants")
public record TenantProperties(List<String> reservedSlugs) {

    public TenantProperties {
        reservedSlugs = reservedSlugs == null ? List.of() : List.copyOf(reservedSlugs);
    }
}
