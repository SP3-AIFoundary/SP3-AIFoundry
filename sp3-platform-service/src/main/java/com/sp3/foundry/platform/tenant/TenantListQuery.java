package com.sp3.foundry.platform.tenant;

import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.error.ApiException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/** Validated listing parameters. Sorting is restricted to an allow-list; page size is capped. */
public record TenantListQuery(
        int page,
        int size,
        Sort sort,
        TenantStatus status,
        String q,
        Instant createdFrom,
        Instant createdTo) {

    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;
    static final int MAX_QUERY_LENGTH = 100;
    static final int MAX_SORT_FIELDS = 3;

    /** API field name -> entity attribute. */
    private static final Map<String, String> SORTABLE = Map.of(
            "name", "name",
            "slug", "slug",
            "status", "status",
            "createdAt", "createdAt",
            "updatedAt", "updatedAt");

    public static TenantListQuery of(Integer page, Integer size, List<String> sortParams, TenantStatus status,
                                     String q, Instant createdFrom, Instant createdTo) {
        List<FieldIssue> issues = new ArrayList<>();

        int p = page == null ? 0 : page;
        if (p < 0) {
            issues.add(new FieldIssue("page", "Must be 0 or greater."));
        }
        int s = size == null ? DEFAULT_SIZE : size;
        if (s < 1 || s > MAX_SIZE) {
            issues.add(new FieldIssue("size", "Must be between 1 and " + MAX_SIZE + "."));
        }
        String query = q == null ? null : q.trim();
        if (query != null && query.length() > MAX_QUERY_LENGTH) {
            issues.add(new FieldIssue("q", "Must be at most " + MAX_QUERY_LENGTH + " characters."));
        }
        if (createdFrom != null && createdTo != null && createdFrom.isAfter(createdTo)) {
            issues.add(new FieldIssue("createdFrom", "Must not be after createdTo."));
        }
        Sort sort = parseSort(sortParams, issues);

        if (!issues.isEmpty()) {
            throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.", issues);
        }
        return new TenantListQuery(p, s, sort, status, query == null || query.isEmpty() ? null : query,
                createdFrom, createdTo);
    }

    private static Sort parseSort(List<String> params, List<FieldIssue> issues) {
        List<Sort.Order> orders = new ArrayList<>();
        if (params != null) {
            if (params.size() > MAX_SORT_FIELDS) {
                issues.add(new FieldIssue("sort", "At most " + MAX_SORT_FIELDS + " sort fields are allowed."));
            }
            for (String raw : params) {
                String[] parts = raw.split(",", -1);
                String attribute = SORTABLE.get(parts[0].trim());
                if (attribute == null || parts.length > 2) {
                    issues.add(new FieldIssue("sort", "Unsupported sort '" + sanitise(raw)
                            + "'. Allowed fields: " + String.join(", ", SORTABLE.keySet().stream().sorted().toList()) + "."));
                    continue;
                }
                Sort.Direction direction = Sort.Direction.ASC;
                if (parts.length == 2) {
                    String d = parts[1].trim();
                    if (d.equalsIgnoreCase("desc")) {
                        direction = Sort.Direction.DESC;
                    } else if (!d.equalsIgnoreCase("asc")) {
                        issues.add(new FieldIssue("sort", "Direction must be asc or desc."));
                        continue;
                    }
                }
                orders.add(new Sort.Order(direction, attribute));
            }
        }
        if (orders.isEmpty()) {
            orders.add(Sort.Order.desc("createdAt"));
        }
        // Deterministic tie-breaker so pages never overlap or skip rows.
        orders.add(Sort.Order.asc("id"));
        return Sort.by(orders);
    }

    private static String sanitise(String raw) {
        String cleaned = raw.replaceAll("[^A-Za-z0-9,._-]", "?");
        return cleaned.length() > 40 ? cleaned.substring(0, 40) : cleaned;
    }

    public Pageable pageable() {
        return PageRequest.of(page, size, sort);
    }
}
