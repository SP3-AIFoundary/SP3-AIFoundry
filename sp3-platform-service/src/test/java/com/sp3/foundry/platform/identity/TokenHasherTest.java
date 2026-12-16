package com.sp3.foundry.platform.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TokenHasherTest {

    @Test
    @DisplayName("secrets are long, URL-safe and unique; hashes are 64 lower-case hex characters and deterministic")
    void secretsAndHashes() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            String s = TokenHasher.newSecret();
            assertThat(s).hasSizeGreaterThanOrEqualTo(43).matches("[A-Za-z0-9_-]+");
            assertThat(seen.add(s)).isTrue();
        }
        String hash = TokenHasher.hash("abc");
        assertThat(hash).matches("[0-9a-f]{64}").isEqualTo(TokenHasher.hash("abc"));
        assertThat(hash).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
