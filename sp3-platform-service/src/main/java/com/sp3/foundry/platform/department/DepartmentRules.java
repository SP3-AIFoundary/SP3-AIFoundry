package com.sp3.foundry.platform.department;

import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.error.ApiException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Checks of department requests that need no database (EPIC-07). */
final class DepartmentRules {

    static final int NAME_MAX = 100;
    static final int DESCRIPTION_MAX = 500;
    static final int MEMBERS_MAX = 1000;

    record Cleaned(String name, String description) {}

    private DepartmentRules() {}

    /** Trims; the name is 1..100 characters without control characters, the description at most 500 (blank means none). */
    static Cleaned clean(String name, String description) {
        List<FieldIssue> issues = new ArrayList<>();
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            issues.add(new FieldIssue("name", "A name is required."));
        } else if (n.length() > NAME_MAX) {
            issues.add(new FieldIssue("name", "The name can have at most " + NAME_MAX + " characters."));
        } else if (n.chars().anyMatch(Character::isISOControl)) {
            issues.add(new FieldIssue("name", "The name must not contain control characters."));
        }
        String d = description == null ? null : description.trim();
        if (d != null && d.isEmpty()) {
            d = null;
        }
        if (d != null && d.length() > DESCRIPTION_MAX) {
            issues.add(new FieldIssue("description", "The description can have at most " + DESCRIPTION_MAX + " characters."));
        }
        if (!issues.isEmpty()) {
            throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.", issues);
        }
        return new Cleaned(n, d);
    }

    /** At most 1000 distinct, non-null user ids; an empty list empties the department. */
    static List<UUID> members(List<UUID> userIds) {
        if (userIds == null) {
            throw ApiException.validation("userIds", "A list of user ids is required (it may be empty).");
        }
        if (userIds.size() > MEMBERS_MAX) {
            throw ApiException.validation("userIds", "At most " + MEMBERS_MAX + " members can be set at once.");
        }
        Set<UUID> distinct = new LinkedHashSet<>();
        for (UUID id : userIds) {
            if (id == null) {
                throw ApiException.validation("userIds", "A user id must not be empty.");
            }
            if (!distinct.add(id)) {
                throw ApiException.validation("userIds", "A user is listed twice.");
            }
        }
        return List.copyOf(distinct);
    }

    /** LIKE pattern for "name contains", with the wildcard characters of the input escaped. */
    static String searchPattern(String q) {
        if (q == null || q.isBlank()) {
            return null;
        }
        String t = q.trim();
        if (t.length() > 100) {
            throw ApiException.validation("q", "The search text can have at most 100 characters.");
        }
        return "%" + t.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    static void checkPaging(int page, int size) {
        if (page < 0 || page > 100_000 || size < 1 || size > 100) {
            throw ApiException.validation("page", "The page must be 0 or more and the size between 1 and 100.");
        }
    }
}
