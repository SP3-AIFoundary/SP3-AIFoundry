package com.sp3.foundry.platform.governance;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Response shapes of the audit APIs (EPIC-11). Actors are shown by display name, never by e-mail address. */
public final class AuditDtos {

    /**
     * One audit entry. {@code actorUserId} is null for platform operators when a tenant looks (a tenant sees "SP3 platform operator"
     * and no id) and for events without a signed-in person. {@code details} holds ids, codes and counts only.
     */
    public record AuditEntry(UUID auditId, Instant occurredAt, UUID tenantId, UUID actorUserId, String actorName, String actorKind,
            String action, String resourceType, String resourceId, String outcome, Map<String, Object> details, String traceId) {}

    /** {@code nextCursor} is null on the last page; pass it back unchanged as {@code cursor}. */
    public record AuditPage(List<AuditEntry> items, String nextCursor, Instant from, Instant to, int limit) {}

    public record ActionList(List<String> actions) {}

    private AuditDtos() {}
}
