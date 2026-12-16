package com.sp3.foundry.platform.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.sp3.foundry.platform.identity.password.PasswordService;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PasswordServiceTest {

    private final PasswordService service = new PasswordService(new IdentityProperties("iss", Duration.ofMinutes(15),
            Duration.ofHours(8), Duration.ofDays(7), Duration.ofDays(7), 5, Duration.ofMinutes(15), 12, true, "http://x", ""));

    @Test
    @DisplayName("hashes with Argon2id, never stores the plain value, and verifies")
    void hashAndVerify() {
        String hash = service.hash("Correct-horse-battery-1");
        assertThat(hash).startsWith("$argon2id$").doesNotContain("Correct-horse");
        assertThat(service.matches("Correct-horse-battery-1", hash)).isTrue();
        assertThat(service.matches("Correct-horse-battery-2", hash)).isFalse();
        assertThat(service.matches("anything", null)).isFalse();
    }

    @Test
    @DisplayName("two hashes of the same password differ (salted)")
    void salted() {
        assertThat(service.hash("Correct-horse-battery-1")).isNotEqualTo(service.hash("Correct-horse-battery-1"));
    }

    @Test
    @DisplayName("policy: minimum length, maximum length, common and repetitive passwords, e-mail name")
    void policy() {
        assertThat(service.violations("short", "a@example.test")).isNotEmpty();
        assertThat(service.violations("x".repeat(129), "a@example.test")).isNotEmpty();
        assertThat(service.violations("password1234", "a@example.test")).isNotEmpty();
        assertThat(service.violations("aaaaaaaaaaaaaaaa", "a@example.test")).isNotEmpty();
        assertThat(service.violations("my-jonathan-secret-99", "jonathan@example.test")).isNotEmpty();
        assertThat(service.violations("Correct-horse-battery-1", "jonathan@example.test")).isEmpty();
        assertThat(service.violations("a passphrase with spaces", null)).isEmpty();
    }

    @Test
    @DisplayName("violation messages never echo the password")
    void messagesDoNotEchoPassword() {
        String secret = "password1234";
        assertThat(String.join(" ", service.violations(secret, "a@example.test"))).doesNotContain(secret);
    }
}
