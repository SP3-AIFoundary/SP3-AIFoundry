package com.sp3.foundry.platform.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sp3.foundry.platform.assistant.AssistantDtos.AccessRequest;
import com.sp3.foundry.platform.assistant.AssistantDtos.PrincipalRef;
import com.sp3.foundry.platform.assistant.AssistantDtos.UpdateAssistantRequest;
import com.sp3.foundry.platform.common.error.ApiException;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AssistantRulesTest {

    private static UpdateAssistantRequest request(String name, String instructions, Double temperature, Integer limit, Double min,
                                                  List<UUID> kbs) {
        return new UpdateAssistantRequest(name, "  A helper  ", instructions, null, null, temperature, limit, min, null, kbs);
    }

    @Test
    @DisplayName("name is trimmed and 1..100 characters")
    void names() {
        assertThat(AssistantRules.basics("  HR Helper ", null).name()).isEqualTo("HR Helper");
        assertThat(AssistantRules.basics("x", "").description()).isNull();
        assertThatThrownBy(() -> AssistantRules.basics("  ", null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> AssistantRules.basics("x".repeat(101), null)).isInstanceOf(ApiException.class);
        assertThat(AssistantRules.basics("x".repeat(100), null).name()).hasSize(100);
        assertThatThrownBy(() -> AssistantRules.basics("a\nb", null)).isInstanceOf(ApiException.class);
    }

    @Test
    @DisplayName("description and instructions are limited and keep line breaks")
    void texts() {
        assertThatThrownBy(() -> AssistantRules.basics("a", "d".repeat(501))).isInstanceOf(ApiException.class);
        UpdateAssistantRequest ok = request("a", "line one\nline two", null, null, null, null);
        assertThat(AssistantRules.draft(ok).instructions()).isEqualTo("line one\nline two");
        assertThat(AssistantRules.draft(request("a", null, null, null, null, null)).instructions()).isEmpty();
        assertThatThrownBy(() -> AssistantRules.draft(request("a", "i".repeat(4001), null, null, null, null)))
                .isInstanceOf(ApiException.class);
        assertThat(AssistantRules.draft(request("a", "i".repeat(4000), null, null, null, null)).instructions()).hasSize(4000);
        assertThatThrownBy(() -> AssistantRules.draft(request("a", "bad\u0000text", null, null, null, null)))
                .isInstanceOf(ApiException.class);
    }

    @Test
    @DisplayName("numbers: defaults, ranges and decimals")
    void numbers() {
        AssistantRules.DraftInput d = AssistantRules.draft(request("a", "x", null, null, null, null));
        assertThat(d.retrievalLimit()).isEqualTo(8);
        assertThat(d.temperature()).isNull();
        assertThat(d.minSimilarity()).isNull();
        AssistantRules.DraftInput e = AssistantRules.draft(request("a", "x", 0.7, 20, 0.35, null));
        assertThat(e.temperature()).isEqualByComparingTo(new BigDecimal("0.70"));
        assertThat(e.minSimilarity()).isEqualByComparingTo(new BigDecimal("0.350"));
        assertThat(e.retrievalLimit()).isEqualTo(20);
        for (UpdateAssistantRequest bad : List.of(request("a", "x", 1.1, null, null, null), request("a", "x", -0.1, null, null, null),
                request("a", "x", 0.123, null, null, null), request("a", "x", null, 0, null, null),
                request("a", "x", null, 21, null, null), request("a", "x", null, null, 1.5, null),
                request("a", "x", null, null, 0.1234, null), request("a", "x", Double.NaN, null, null, null))) {
            assertThatThrownBy(() -> AssistantRules.draft(bad)).isInstanceOf(ApiException.class);
        }
        UpdateAssistantRequest tokens = new UpdateAssistantRequest("a", null, "x", null, 100_001, null, null, null, null, null);
        assertThatThrownBy(() -> AssistantRules.draft(tokens)).isInstanceOf(ApiException.class);
    }

    @Test
    @DisplayName("knowledge bases: at most 10, no duplicates")
    void knowledgeBases() {
        List<UUID> eleven = java.util.stream.IntStream.range(0, 11).mapToObj(i -> UUID.randomUUID()).toList();
        assertThatThrownBy(() -> AssistantRules.draft(request("a", "x", null, null, null, eleven))).isInstanceOf(ApiException.class);
        UUID one = UUID.randomUUID();
        assertThatThrownBy(() -> AssistantRules.draft(request("a", "x", null, null, null, List.of(one, one))))
                .isInstanceOf(ApiException.class);
        assertThat(AssistantRules.draft(request("a", "x", null, null, null, eleven.subList(0, 10))).knowledgeBaseIds()).hasSize(10);
    }

    @Test
    @DisplayName("access: ALL has no principals, RESTRICTED needs 1..50 without duplicates")
    void access() {
        UUID role = UUID.randomUUID();
        UUID dep = UUID.randomUUID();
        assertThat(AssistantRules.access(new AccessRequest("ALL", null)).restricted()).isFalse();
        AssistantRules.Access restricted = AssistantRules.access(new AccessRequest("RESTRICTED",
                List.of(new PrincipalRef("ROLE", role), new PrincipalRef("DEPARTMENT", dep))));
        assertThat(restricted.restricted()).isTrue();
        assertThat(restricted.roleIds()).containsExactly(role);
        assertThat(restricted.departmentIds()).containsExactly(dep);
        for (AccessRequest bad : List.of(new AccessRequest("MAYBE", null), new AccessRequest(null, null),
                new AccessRequest("ALL", List.of(new PrincipalRef("ROLE", role))), new AccessRequest("RESTRICTED", List.of()),
                new AccessRequest("RESTRICTED", List.of(new PrincipalRef("USER", role))),
                new AccessRequest("RESTRICTED", List.of(new PrincipalRef("ROLE", role), new PrincipalRef("ROLE", role))),
                new AccessRequest("RESTRICTED", List.of(new PrincipalRef("ROLE", null))))) {
            assertThatThrownBy(() -> AssistantRules.access(bad)).isInstanceOf(ApiException.class);
        }
        List<PrincipalRef> many = java.util.stream.IntStream.range(0, 51)
                .mapToObj(i -> new PrincipalRef("DEPARTMENT", UUID.randomUUID())).toList();
        assertThatThrownBy(() -> AssistantRules.access(new AccessRequest("RESTRICTED", many))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> AssistantRules.access(null)).isInstanceOf(ApiException.class);
    }
}
