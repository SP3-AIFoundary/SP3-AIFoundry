package com.sp3.foundry.platform.department;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sp3.foundry.platform.common.error.ApiException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DepartmentRulesTest {

    private static String field(ApiException e) {
        return e.details().get(0).field();
    }

    @Test
    @DisplayName("names are trimmed; blank, too long and control characters are refused")
    void names() {
        assertThat(DepartmentRules.clean("  Finance  ", null).name()).isEqualTo("Finance");
        assertThat(DepartmentRules.clean("a".repeat(100), null).name()).hasSize(100);
        assertThatThrownBy(() -> DepartmentRules.clean("  ", null)).isInstanceOfSatisfying(ApiException.class, e -> assertThat(field(e)).isEqualTo("name"));
        assertThatThrownBy(() -> DepartmentRules.clean(null, null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> DepartmentRules.clean("a".repeat(101), null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> DepartmentRules.clean("Fin\u0007ance", null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> DepartmentRules.clean("Fin\nance", null)).isInstanceOf(ApiException.class);
    }

    @Test
    @DisplayName("descriptions: blank means none, 500 characters at most")
    void descriptions() {
        assertThat(DepartmentRules.clean("A", "   ").description()).isNull();
        assertThat(DepartmentRules.clean("A", " hello ").description()).isEqualTo("hello");
        assertThat(DepartmentRules.clean("A", "d".repeat(500)).description()).hasSize(500);
        assertThatThrownBy(() -> DepartmentRules.clean("A", "d".repeat(501))).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(field(e)).isEqualTo("description"));
    }

    @Test
    @DisplayName("both a bad name and a bad description are reported together")
    void bothIssues() {
        assertThatThrownBy(() -> DepartmentRules.clean("", "d".repeat(501))).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.details()).hasSize(2));
    }

    @Test
    @DisplayName("member lists: distinct, not null, at most 1000, empty allowed")
    void members() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        assertThat(DepartmentRules.members(List.of(a, b))).containsExactly(a, b);
        assertThat(DepartmentRules.members(List.of())).isEmpty();
        assertThatThrownBy(() -> DepartmentRules.members(null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> DepartmentRules.members(List.of(a, a))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> DepartmentRules.members(Arrays.asList(a, null))).isInstanceOf(ApiException.class);
        List<UUID> many = new ArrayList<>();
        for (int i = 0; i < DepartmentRules.MEMBERS_MAX + 1; i++) {
            many.add(UUID.randomUUID());
        }
        assertThatThrownBy(() -> DepartmentRules.members(many)).isInstanceOf(ApiException.class);
        assertThat(DepartmentRules.members(many.subList(0, DepartmentRules.MEMBERS_MAX))).hasSize(DepartmentRules.MEMBERS_MAX);
    }

    @Test
    @DisplayName("search text: wildcards are escaped, blank means no filter, long text is refused")
    void search() {
        assertThat(DepartmentRules.searchPattern(null)).isNull();
        assertThat(DepartmentRules.searchPattern("  ")).isNull();
        assertThat(DepartmentRules.searchPattern(" fin ")).isEqualTo("%fin%");
        assertThat(DepartmentRules.searchPattern("100%_\\")).isEqualTo("%100\\%\\_\\\\%");
        assertThatThrownBy(() -> DepartmentRules.searchPattern("x".repeat(101))).isInstanceOf(ApiException.class);
    }

    @Test
    @DisplayName("paging limits")
    void paging() {
        DepartmentRules.checkPaging(0, 1);
        DepartmentRules.checkPaging(100_000, 100);
        assertThatThrownBy(() -> DepartmentRules.checkPaging(-1, 20)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> DepartmentRules.checkPaging(0, 0)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> DepartmentRules.checkPaging(0, 101)).isInstanceOf(ApiException.class);
    }
}
