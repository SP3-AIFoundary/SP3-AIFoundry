package com.sp3.foundry.platform.tenant;

import java.util.UUID;

/**
 * Domain event published after a tenant is created.
 *
 * <p>Integration point only: EPIC-02 will consume it to invite the initial customer administrator and EPIC-10 to
 * assign a plan and quota. In EPIC-01 nothing consumes it, so no invitation is sent and no plan is assigned
 * (documented limitation, not a stub). The event carries no personal data.
 */
public record TenantCreated(UUID tenantId, String slug) {}
