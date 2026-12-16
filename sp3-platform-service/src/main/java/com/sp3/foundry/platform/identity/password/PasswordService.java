package com.sp3.foundry.platform.identity.password;

import com.sp3.foundry.platform.identity.IdentityProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Password hashing (Argon2id) and policy (decision A-03: at least 12 characters, no composition rules, a deny list of
 * common passwords). The deny list is a small built-in set, NOT a breached-password service; integrating one is a
 * recorded limitation. Passwords are never logged or returned.
 */
@Service
public class PasswordService {

    static final int MAX_LENGTH = 128;

    private static final Set<String> COMMON = Set.of(
            "password1234", "password12345", "passwordpassword", "123456789012", "1234567890123", "qwertyuiop12",
            "qwertyuiopas", "qwerty123456", "letmein12345", "welcome12345", "administrator", "iloveyou1234",
            "changeme1234", "abcdefghijkl", "abc123456789", "p@ssw0rd1234", "admin1234567", "111111111111");

    private final PasswordEncoder encoder = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    /** Precomputed so that an unknown account costs the same time as a wrong password (no user enumeration by timing). */
    private final String dummyHash = encoder.encode("sp3-not-a-real-password");
    private final int minLength;

    public PasswordService(IdentityProperties properties) {
        this.minLength = properties.passwordMinLength();
    }

    public String hash(String rawPassword) {
        return encoder.encode(rawPassword);
    }

    public boolean matches(String rawPassword, String hash) {
        return hash != null && encoder.matches(rawPassword, hash);
    }

    public void spendComparableTime(String rawPassword) {
        encoder.matches(rawPassword, dummyHash);
    }

    /** Returns the problems with a proposed password (empty = acceptable). Messages never echo the password. */
    public List<String> violations(String password, String email) {
        List<String> problems = new ArrayList<>();
        if (password == null || password.length() < minLength) {
            problems.add("Must be at least " + minLength + " characters long.");
            return problems;
        }
        if (password.length() > MAX_LENGTH) {
            problems.add("Must be at most " + MAX_LENGTH + " characters long.");
            return problems;
        }
        String lower = password.toLowerCase(Locale.ROOT);
        if (COMMON.contains(lower) || password.chars().distinct().count() < 5) {
            problems.add("This password is too common or too repetitive.");
        }
        if (email != null) {
            String local = email.toLowerCase(Locale.ROOT).split("@", 2)[0];
            if (local.length() >= 4 && lower.contains(local)) {
                problems.add("Must not contain your e-mail name.");
            }
        }
        return problems;
    }
}
