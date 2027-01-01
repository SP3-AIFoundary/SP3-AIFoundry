package com.sp3.foundry.platform.governance;

import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.error.ApiException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The validated filter of an audit query. Period: default the last 7 days, at most 92 days (decision of the analysis, so a query always
 * hits the indexes and an export stays small). All text filters are shape-checked, so nothing user-typed reaches the query unchecked.
 */
public record AuditFilter(Instant from, Instant to, String action, UUID actorUserId, String resourceType, String resourceId, String outcome,
        UUID tenantId) {

    public static final Duration MAX_PERIOD = Duration.ofDays(92);
    static final Duration DEFAULT_PERIOD = Duration.ofDays(7);
    private static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]{0,59}$");
    private static final Pattern TYPE = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,59}$");
    private static final Pattern RESOURCE_ID = Pattern.compile("^[A-Za-z0-9_.:-]{1,100}$");
    private static final List<String> OUTCOMES = List.of("SUCCESS", "FAILURE", "DENIED");

    public static AuditFilter of(Clock clock, Instant from, Instant to, String action, UUID actorUserId, String resourceType,
            String resourceId, String outcome, UUID tenantId) {
        List<FieldIssue> issues = new ArrayList<>();
        Instant end = to != null ? to : clock.instant();
        Instant start = from != null ? from : end.minus(DEFAULT_PERIOD);
        if (!start.isBefore(end)) {
            issues.add(new FieldIssue("from", "Must be before to."));
        } else if (Duration.between(start, end).compareTo(MAX_PERIOD) > 0) {
            issues.add(new FieldIssue("from", "The period can be at most 92 days."));
        }
        String act = blank(action);
        if (act != null && !CODE.matcher(act).matches()) {
            issues.add(new FieldIssue("action", "Must be an action code such as DOCUMENT_ARCHIVED."));
        }
        String type = blank(resourceType);
        if (type != null && !TYPE.matcher(type).matches()) {
            issues.add(new FieldIssue("resourceType", "Must be a resource type code such as DOCUMENT."));
        }
        String rid = blank(resourceId);
        if (rid != null && !RESOURCE_ID.matcher(rid).matches()) {
            issues.add(new FieldIssue("resourceId", "Contains characters that are not allowed."));
        }
        String out = blank(outcome);
        if (out != null && !OUTCOMES.contains(out)) {
            issues.add(new FieldIssue("outcome", "Must be one of SUCCESS, FAILURE, DENIED."));
        }
        if (!issues.isEmpty()) {
            throw ApiException.badRequest("VALIDATION_FAILED", "The filter is not valid.", issues);
        }
        return new AuditFilter(start, end, act, actorUserId, type == null ? null : type, rid, out, tenantId);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
