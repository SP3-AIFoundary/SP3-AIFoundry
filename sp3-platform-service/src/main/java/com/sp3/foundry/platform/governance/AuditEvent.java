package com.sp3.foundry.platform.governance;

import java.util.Map;
import java.util.UUID;

/**
 * Audit event contract used by EPIC-01. EPIC-11 may replace the recorder implementation without changing callers.
 * {@code details} must never contain secrets or personal data such as e-mail addresses.
 */
public record AuditEvent(
        UUID tenantId,
        UUID actorUserId,
        String action,
        String resourceType,
        String resourceId,
        AuditOutcome outcome,
        Map<String, Object> details) {}
