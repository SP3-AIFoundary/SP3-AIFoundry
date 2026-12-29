package com.sp3.foundry.platform.subscription;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sp3.foundry.platform.common.api.FieldIssue;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Pure rules for limit objects: checking what an administrator sends, combining plan and overrides, and the warning thresholds (U-06). */
public final class LimitRules {

    /** The database accepts whole numbers of up to 15 digits. */
    static final long MAX_VALUE = 999_999_999_999_999L;
    public static final int WARN_PERCENT = 80;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private LimitRules() {}

    /**
     * Checks an incoming limit object: known keys only, whole numbers from 0 to {@link #MAX_VALUE}, overage_policy BLOCK or ALLOW.
     * Problems are added to {@code issues} under {@code field}. Returns the cleaned object (keys sorted), which is empty when
     * there were problems or nothing was sent.
     */
    public static Map<String, Object> validate(Map<String, Object> raw, String field, List<FieldIssue> issues) {
        Map<String, Object> clean = new TreeMap<>();
        if (raw == null) {
            return clean;
        }
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            String name = e.getKey();
            Object value = e.getValue();
            if (LimitKey.OVERAGE_POLICY.equals(name)) {
                if (value instanceof String s && (s.equals("BLOCK") || s.equals("ALLOW"))) {
                    clean.put(name, s);
                } else {
                    issues.add(new FieldIssue(field, "overage_policy must be BLOCK or ALLOW."));
                }
                continue;
            }
            if (LimitKey.byJson(name).isEmpty()) {
                issues.add(new FieldIssue(field, "'" + printable(name) + "' is not a known limit."));
                continue;
            }
            Long number = wholeNumber(value);
            if (number == null) {
                issues.add(new FieldIssue(field, name + " must be a whole number from 0 to " + MAX_VALUE + "."));
            } else {
                clean.put(name, number);
            }
        }
        return issues.isEmpty() ? clean : new TreeMap<>();
    }

    private static String printable(String name) {
        String s = name.replaceAll("[\\p{Cntrl}]", "?");
        return s.length() > 40 ? s.substring(0, 40) + "..." : s;
    }

    static Long wholeNumber(Object value) {
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            long v = ((Number) value).longValue();
            return v >= 0 && v <= MAX_VALUE ? v : null;
        }
        if (value instanceof BigInteger b) {
            return b.signum() >= 0 && b.compareTo(BigInteger.valueOf(MAX_VALUE)) <= 0 ? b.longValueExact() : null;
        }
        if (value instanceof BigDecimal d) {
            try {
                return wholeNumber(d.toBigIntegerExact());
            } catch (ArithmeticException e) {
                return null;
            }
        }
        if (value instanceof Double d && d == Math.rint(d) && !d.isInfinite()) {
            return wholeNumber(BigDecimal.valueOf(d));
        }
        return null;
    }

    public static String toJson(Map<String, Object> limits) {
        try {
            return MAPPER.writeValueAsString(limits);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Limits could not be written", e);
        }
    }

    public static Map<String, Object> parse(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return MAPPER.readValue(json, MAP);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored limits are not valid", e);
        }
    }

    /** Plan limits with the tenant's overrides on top. Unknown keys that a later version may have stored are ignored. */
    public static Map<String, Object> combine(Map<String, Object> plan, Map<String, Object> overrides) {
        Map<String, Object> all = new TreeMap<>(plan);
        all.putAll(overrides);
        return all;
    }

    static Map<String, Long> numbers(Map<String, Object> all) {
        Map<String, Long> out = new TreeMap<>();
        for (LimitKey key : LimitKey.values()) {
            Object v = all.get(key.json());
            if (v instanceof Number n) {
                out.put(key.json(), n.longValue());
            }
        }
        return out;
    }

    public static boolean overageAllowed(Map<String, Object> all) {
        return "ALLOW".equals(all.get(LimitKey.OVERAGE_POLICY));
    }

    /** OK below 80 %, WARNING from 80 %, REACHED from 100 % (a limit of zero is always reached). */
    public static String level(long used, Long limit) {
        if (limit == null) {
            return "NONE";
        }
        if (used >= limit) {
            return "REACHED";
        }
        return used * 100 >= limit * WARN_PERCENT ? "WARNING" : "OK";
    }

    public static Integer percent(long used, Long limit) {
        if (limit == null) {
            return null;
        }
        if (limit == 0) {
            return 100;
        }
        return (int) Math.min(100, used * 100 / limit);
    }
}
