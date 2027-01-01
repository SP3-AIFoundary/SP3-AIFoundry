package com.sp3.foundry.platform.governance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AuditDetailsGuardTest {

    @Test
    @DisplayName("ids, codes, counts and field names pass unchanged")
    void allowed() {
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("status", "SUSPENDED");
        in.put("rows", 12);
        in.put("truncated", false);
        in.put("changedFields", List.of("name", "ownerContactEmail"));
        in.put("mustChangePassword", true);
        in.put("hasComment", true);
        in.put("vectorsDeleted", 4);
        in.put("before", null);
        assertThat(AuditDetailsGuard.sanitize("X", in)).containsExactlyEntriesOf(in);
    }

    @Test
    @DisplayName("secret and personal keys are dropped, whatever their value")
    void forbiddenKeys() {
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("email", "x");
        in.put("newPassword", "x");
        in.put("accessToken", "x");
        in.put("api_key", "x");
        in.put("secretRef", "x");
        in.put("question", "x");
        in.put("answerText", "x");
        in.put("comment", "x");
        in.put("instructions", "x");
        in.put("body", "x");
        in.put("code", "OK");
        assertThat(AuditDetailsGuard.sanitize("X", in)).containsOnlyKeys("code");
    }

    @Test
    @DisplayName("e-mail-shaped values are dropped, also inside lists and nested objects")
    void emailValues() {
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("target", "someone@example.test");
        in.put("list", List.of("fine", "other@example.test"));
        in.put("nested", Map.of("x", "a@b.cd", "y", 1));
        in.put("note", "write to us at help@example.test please");
        Map<String, Object> out = AuditDetailsGuard.sanitize("X", in);
        assertThat(out).containsOnlyKeys("list", "nested");
        assertThat(out.get("list")).isEqualTo(List.of("fine"));
        assertThat(out.get("nested")).isEqualTo(Map.of("y", 1));
    }

    @Test
    @DisplayName("null and empty details give an empty map")
    void empty() {
        assertThat(AuditDetailsGuard.sanitize("X", null)).isEmpty();
        assertThat(AuditDetailsGuard.sanitize("X", Map.of())).isEmpty();
    }
}
