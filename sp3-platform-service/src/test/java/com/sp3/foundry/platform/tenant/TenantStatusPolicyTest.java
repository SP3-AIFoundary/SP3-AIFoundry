package com.sp3.foundry.platform.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class TenantStatusPolicyTest {

    private final TenantStatusPolicy policy = new TenantStatusPolicy();

    static Stream<Arguments> allowed() {
        return Stream.of(
                Arguments.of(TenantStatus.PENDING, TenantStatus.ACTIVE),
                Arguments.of(TenantStatus.PENDING, TenantStatus.CLOSED),
                Arguments.of(TenantStatus.ACTIVE, TenantStatus.SUSPENDED),
                Arguments.of(TenantStatus.ACTIVE, TenantStatus.CLOSED),
                Arguments.of(TenantStatus.SUSPENDED, TenantStatus.ACTIVE),
                Arguments.of(TenantStatus.SUSPENDED, TenantStatus.CLOSED));
    }

    @ParameterizedTest(name = "{0} -> {1} is allowed")
    @MethodSource("allowed")
    void approvedTransitionsAreAllowed(TenantStatus from, TenantStatus to) {
        assertThat(policy.isAllowed(from, to)).isTrue();
    }

    @Test
    @DisplayName("every pair not in the approved matrix is rejected (exhaustive)")
    void everyOtherPairIsRejected() {
        Set<String> allowedPairs = Set.of(
                "PENDING>ACTIVE", "PENDING>CLOSED",
                "ACTIVE>SUSPENDED", "ACTIVE>CLOSED",
                "SUSPENDED>ACTIVE", "SUSPENDED>CLOSED");
        for (TenantStatus from : TenantStatus.values()) {
            for (TenantStatus to : TenantStatus.values()) {
                boolean expected = allowedPairs.contains(from + ">" + to);
                assertThat(policy.isAllowed(from, to)).as("%s -> %s", from, to).isEqualTo(expected);
            }
        }
    }

    @Test
    @DisplayName("CLOSED is terminal")
    void closedIsTerminal() {
        assertThat(policy.allowedTargets(TenantStatus.CLOSED)).isEmpty();
    }

    @Test
    @DisplayName("a reason is required only for SUSPENDED and CLOSED")
    void reasonRules() {
        assertThat(policy.requiresReason(TenantStatus.SUSPENDED)).isTrue();
        assertThat(policy.requiresReason(TenantStatus.CLOSED)).isTrue();
        assertThat(policy.requiresReason(TenantStatus.ACTIVE)).isFalse();
        assertThat(policy.requiresReason(TenantStatus.PENDING)).isFalse();
    }
}
