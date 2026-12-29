package com.sp3.foundry.platform.subscription;

import com.sp3.foundry.platform.common.error.ApiException;
import java.util.List;
import java.util.regex.Pattern;

/** ETag helpers: plans and subscriptions travel with their version as the quoted ETag and come back in If-Match (same contract as the other epics). */
public final class SubscriptionIfMatch {

    private static final Pattern ETAG = Pattern.compile("^\"(\\d{1,18})\"$");

    private SubscriptionIfMatch() {}

    public static String etag(long version) {
        return "\"" + version + "\"";
    }

    public static long parse(String header) {
        if (header == null || header.isBlank()) {
            throw ApiException.preconditionRequired("IF_MATCH_REQUIRED",
                    "The If-Match header with the current ETag of the resource is required.");
        }
        var m = ETAG.matcher(header.trim());
        if (!m.matches()) {
            throw ApiException.badRequest("INVALID_IF_MATCH", "The If-Match header is not a valid ETag.", List.of());
        }
        return Long.parseLong(m.group(1));
    }

    /** Like {@link #parse} but a missing header gives null (used where no version exists yet). */
    public static Long parseOptional(String header) {
        return header == null || header.isBlank() ? null : parse(header);
    }
}
