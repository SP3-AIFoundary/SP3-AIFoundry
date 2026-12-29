package com.sp3.foundry.platform.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import com.sp3.foundry.platform.common.api.FieldIssue;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LimitRulesTest {

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    @DisplayName("known keys with whole numbers are accepted and sorted")
    void accepts() {
        List<FieldIssue> issues = new ArrayList<>();
        Map<String, Object> clean = LimitRules.validate(
                map("max_users", 5, "max_documents", 10L, "overage_policy", "ALLOW", "monthly_input_tokens", new BigDecimal("100")), "limits", issues);
        assertThat(issues).isEmpty();
        assertThat(clean).containsEntry("max_users", 5L).containsEntry("max_documents", 10L)
                .containsEntry("overage_policy", "ALLOW").containsEntry("monthly_input_tokens", 100L);
        assertThat(new ArrayList<>(clean.keySet())).containsExactly("max_documents", "max_users", "monthly_input_tokens", "overage_policy");
    }

    @Test
    @DisplayName("null input is empty and fine")
    void nullInput() {
        List<FieldIssue> issues = new ArrayList<>();
        assertThat(LimitRules.validate(null, "limits", issues)).isEmpty();
        assertThat(issues).isEmpty();
    }

    @Test
    @DisplayName("unknown keys, negative, fractional, text and too large numbers are rejected")
    void rejects() {
        for (Object bad : new Object[] {-1, 1.5, "7", 1_000_000_000_000_000L, Boolean.TRUE, new BigDecimal("2.5")}) {
            List<FieldIssue> issues = new ArrayList<>();
            Map<String, Object> clean = LimitRules.validate(map("max_users", bad), "limits", issues);
            assertThat(issues).as("value %s", bad).hasSize(1);
            assertThat(clean).isEmpty();
        }
        List<FieldIssue> issues = new ArrayList<>();
        LimitRules.validate(map("max_gadgets", 3), "limits", issues);
        assertThat(issues).hasSize(1);
        assertThat(issues.get(0).message()).contains("max_gadgets");
    }

    @Test
    @DisplayName("overage_policy accepts only BLOCK or ALLOW")
    void overagePolicy() {
        List<FieldIssue> issues = new ArrayList<>();
        LimitRules.validate(map("overage_policy", "MAYBE"), "limits", issues);
        assertThat(issues).hasSize(1);
        issues.clear();
        LimitRules.validate(map("overage_policy", 1), "limits", issues);
        assertThat(issues).hasSize(1);
    }

    @Test
    @DisplayName("control characters in an unknown key are not echoed")
    void printable() {
        List<FieldIssue> issues = new ArrayList<>();
        LimitRules.validate(map("bad\nkey", 1), "limits", issues);
        assertThat(issues.get(0).message()).doesNotContain("\n");
    }

    @Test
    @DisplayName("the maximum value is accepted, one more is not")
    void bounds() {
        assertThat(LimitRules.wholeNumber(LimitRules.MAX_VALUE)).isEqualTo(LimitRules.MAX_VALUE);
        assertThat(LimitRules.wholeNumber(LimitRules.MAX_VALUE + 1)).isNull();
        assertThat(LimitRules.wholeNumber(0)).isEqualTo(0L);
        assertThat(LimitRules.wholeNumber(Double.POSITIVE_INFINITY)).isNull();
        assertThat(LimitRules.wholeNumber(3.0d)).isEqualTo(3L);
    }

    @Test
    @DisplayName("json round trip")
    void json() {
        Map<String, Object> m = map("max_users", 5L);
        assertThat(LimitRules.parse(LimitRules.toJson(m)).get("max_users")).isEqualTo(5);
        assertThat(LimitRules.parse(null)).isEmpty();
        assertThat(LimitRules.parse("  ")).isEmpty();
    }

    @Test
    @DisplayName("overrides win over the plan, other plan values stay")
    void combine() {
        Map<String, Object> all = LimitRules.combine(map("max_users", 5L, "max_documents", 10L), map("max_users", 9L));
        assertThat(all).containsEntry("max_users", 9L).containsEntry("max_documents", 10L);
    }

    @Test
    @DisplayName("numbers lists only known numeric keys")
    void numbers() {
        Map<String, Long> n = LimitRules.numbers(map("max_users", 5, "overage_policy", "ALLOW", "future_key", 3));
        assertThat(n).containsOnlyKeys("max_users");
    }

    @Test
    @DisplayName("overage is allowed only with ALLOW")
    void overage() {
        assertThat(LimitRules.overageAllowed(map("overage_policy", "ALLOW"))).isTrue();
        assertThat(LimitRules.overageAllowed(map("overage_policy", "BLOCK"))).isFalse();
        assertThat(LimitRules.overageAllowed(map())).isFalse();
    }

    @Test
    @DisplayName("levels: none, ok, warning from 80 percent, reached at 100 percent, zero limit is reached")
    void level() {
        assertThat(LimitRules.level(5, null)).isEqualTo("NONE");
        assertThat(LimitRules.level(79, 100L)).isEqualTo("OK");
        assertThat(LimitRules.level(80, 100L)).isEqualTo("WARNING");
        assertThat(LimitRules.level(99, 100L)).isEqualTo("WARNING");
        assertThat(LimitRules.level(100, 100L)).isEqualTo("REACHED");
        assertThat(LimitRules.level(150, 100L)).isEqualTo("REACHED");
        assertThat(LimitRules.level(0, 0L)).isEqualTo("REACHED");
        assertThat(LimitRules.level(4, 5L)).isEqualTo("WARNING");
        assertThat(LimitRules.level(3, 5L)).isEqualTo("OK");
    }

    @Test
    @DisplayName("percent is capped at 100 and null without a limit")
    void percent() {
        assertThat(LimitRules.percent(1, null)).isNull();
        assertThat(LimitRules.percent(0, 0L)).isEqualTo(100);
        assertThat(LimitRules.percent(50, 200L)).isEqualTo(25);
        assertThat(LimitRules.percent(500, 200L)).isEqualTo(100);
    }

    @Test
    @DisplayName("every limit key has a distinct json name and words for messages")
    void keys() {
        assertThat(LimitKey.values()).extracting(LimitKey::json).doesNotHaveDuplicates();
        for (LimitKey k : LimitKey.values()) {
            assertThat(k.what()).isNotBlank();
            assertThat(LimitKey.byJson(k.json())).contains(k);
        }
        assertThat(LimitKey.byJson("nope")).isEmpty();
    }
}
