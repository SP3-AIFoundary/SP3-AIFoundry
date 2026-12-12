package com.sp3.foundry.platform.governance;

/**
 * Integration point with EPIC-11 (Audit and Governance).
 *
 * <p>{@link #record} MUST run inside the caller's transaction so a business change and its audit entry commit
 * or roll back together. {@link #recordIndependently} commits on its own and is used for rejected attempts, whose
 * business transaction is rolled back but whose audit entry must survive.
 */
public interface AuditRecorder {

    void record(AuditEvent event);

    void recordIndependently(AuditEvent event);
}
