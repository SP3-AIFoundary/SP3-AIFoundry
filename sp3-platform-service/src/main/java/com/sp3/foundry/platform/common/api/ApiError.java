package com.sp3.foundry.platform.common.api;

import java.util.List;

/**
 * Stable error contract from API_AND_DEPENDENCIES.md: {code, message, traceId, details}.
 * Never carries stack traces, internal identifiers, secrets or information about other tenants.
 */
public record ApiError(String code, String message, String traceId, List<FieldIssue> details) {}
