package com.sp3.foundry.platform.governance;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps personal and secret data out of audit details (decision E-07). Details may hold ids, codes, counts and the names of fields that
 * changed, never content. The guard drops (and logs the key name and the action, never the value):
 * <ul>
 *   <li>any entry whose key names a secret or personal field (e-mail, password, token, secret, key, question, answer, comment, text ...);</li>
 *   <li>any text value that looks like an e-mail address.</li>
 * </ul>
 * It never fails the business action: a dropped entry is a programming slip that shows up in the log, not an error for the person.
 */
public final class AuditDetailsGuard {

    private static final Logger log = LoggerFactory.getLogger(AuditDetailsGuard.class);

    private static final Pattern EMAIL_SHAPED = Pattern.compile("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");
    private static final List<String> FORBIDDEN_PARTS = List.of("email", "password", "passwd", "passphrase", "secret", "token", "apikey",
            "authorization", "credential", "question", "answer", "comment", "prompt", "content", "passage", "instruction", "vector");
    /** Keys that contain a forbidden part but carry no secret: flags and counters. */
    private static final Set<String> ALLOWED = Set.of("mustchangepassword", "inputtokens", "outputtokens", "embeddingtokens", "tokencount",
            "tokenscounted", "hascomment", "commentchanged", "vectorsdeleted", "answerstatus");
    private static final int MAX_DEPTH = 4;

    private AuditDetailsGuard() {}

    public static Map<String, Object> sanitize(String action, Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return Map.of();
        }
        return map(action, details, 0);
    }

    static boolean forbiddenKey(String key) {
        if (key == null) {
            return true;
        }
        String normalised = key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (ALLOWED.contains(normalised)) {
            return false;
        }
        for (String part : FORBIDDEN_PARTS) {
            if (normalised.contains(part)) {
                return true;
            }
        }
        return normalised.equals("text") || normalised.equals("body") || normalised.equals("message");
    }

    private static Map<String, Object> map(String action, Map<?, ?> in, int depth) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : in.entrySet()) {
            String key = String.valueOf(e.getKey());
            if (forbiddenKey(key)) {
                log.warn("Audit details of {} had an entry that is not allowed and was dropped: key={}", action, key);
                continue;
            }
            Object value = value(action, key, e.getValue(), depth + 1);
            if (value != DROP) {
                out.put(key, value);
            }
        }
        return out;
    }

    private static final Object DROP = new Object();

    private static Object value(String action, String key, Object v, int depth) {
        if (v == null || v instanceof Number || v instanceof Boolean || v instanceof Enum<?>) {
            return v;
        }
        if (v instanceof Map<?, ?> m) {
            return depth > MAX_DEPTH ? DROP : map(action, m, depth);
        }
        if (v instanceof Iterable<?> it) {
            if (depth > MAX_DEPTH) {
                return DROP;
            }
            List<Object> list = new ArrayList<>();
            for (Object item : it) {
                Object kept = value(action, key, item, depth + 1);
                if (kept != DROP) {
                    list.add(kept);
                }
            }
            return list;
        }
        String text = v.toString();
        if (EMAIL_SHAPED.matcher(text).find()) {
            log.warn("Audit details of {} had a value that looks like an e-mail address and was dropped: key={}", action, key);
            return DROP;
        }
        return v instanceof CharSequence ? text : text;
    }
}
