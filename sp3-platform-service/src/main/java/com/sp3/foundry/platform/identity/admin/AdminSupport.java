package com.sp3.foundry.platform.identity.admin;

import com.sp3.foundry.platform.common.error.ApiException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Small validation helpers shared by the management services. */
final class AdminSupport {

    static final Set<String> STATUS_FILTER = Set.of("ACTIVE", "INVITED", "DEACTIVATED");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+$");
    private static final int MAX_PAGE = 100_000;

    private AdminSupport() {}

    static String normaliseEmail(String email) {
        String value = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty() || value.length() > 320 || !EMAIL.matcher(value).matches()) {
            throw ApiException.validation("email", "Must be a valid e-mail address.");
        }
        return value;
    }

    static String cleanName(String name) {
        String value = name == null ? "" : name.trim();
        if (value.isEmpty() || value.length() > 200) {
            throw ApiException.validation("displayName", "Must be between 1 and 200 characters.");
        }
        return value;
    }

    static String statusFilter(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        if (!STATUS_FILTER.contains(status)) {
            throw ApiException.validation("status", "Must be one of ACTIVE, INVITED, DEACTIVATED.");
        }
        return status;
    }

    static void checkPaging(int page, int size) {
        if (page < 0 || page > MAX_PAGE) {
            throw ApiException.validation("page", "Must be between 0 and " + MAX_PAGE + ".");
        }
        if (size < 1 || size > 100) {
            throw ApiException.validation("size", "Must be between 1 and 100.");
        }
    }

    /** Case-insensitive "contains" pattern with LIKE wildcards in the user's text escaped. */
    static String searchPattern(String q) {
        if (q == null || q.isBlank()) {
            return null;
        }
        String text = q.trim();
        if (text.length() > 100) {
            throw ApiException.validation("q", "Must be at most 100 characters.");
        }
        return "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    static int totalPages(long total, int size) {
        return (int) Math.ceil(total / (double) size);
    }
}
