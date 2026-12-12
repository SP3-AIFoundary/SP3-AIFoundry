package com.sp3.foundry.platform.governance;

/** Must stay within the values allowed by governance.audit_logs (ck_audit_logs_outcome). */
public enum AuditOutcome {
    SUCCESS,
    FAILURE,
    DENIED
}
