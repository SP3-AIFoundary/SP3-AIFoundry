package com.sp3.foundry.platform.assistant;

import com.sp3.foundry.platform.common.error.ApiException;
import java.util.List;
import java.util.regex.Pattern;

/** ETag helpers: the version of the assistant travels as the quoted ETag and comes back in If-Match (same contract as EPIC-03/04). */
final class AssistantIfMatch {

    private static final Pattern ETAG = Pattern.compile("^\"(\\d{1,18})\"$");

    private AssistantIfMatch() {}

    static String etag(long version) {
        return "\"" + version + "\"";
    }

    static long parse(String header) {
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
}
