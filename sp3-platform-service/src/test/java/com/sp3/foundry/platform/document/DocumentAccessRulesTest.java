package com.sp3.foundry.platform.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.document.DocumentAccessDtos.AccessRequest;
import com.sp3.foundry.platform.document.DocumentAccessDtos.PrincipalRef;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DocumentAccessRulesTest {

    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    private static AccessRequest req(String mode, PrincipalRef... principals) {
        return new AccessRequest(mode, List.of(principals));
    }

    private static String field(ApiException e) {
        return e.details().get(0).field();
    }

    @Test
    @DisplayName("TENANT without principals is accepted, with absent list too")
    void openDocument() {
        assertThat(DocumentAccessRules.normalize(req("TENANT")).restricted()).isFalse();
        assertThat(DocumentAccessRules.normalize(new AccessRequest("TENANT", null)).userIds()).isEmpty();
    }

    @Test
    @DisplayName("RESTRICTED splits users and departments and keeps the order")
    void restricted() {
        var n = DocumentAccessRules.normalize(req("RESTRICTED", new PrincipalRef("USER", B), new PrincipalRef("DEPARTMENT", A), new PrincipalRef("USER", A)));
        assertThat(n.restricted()).isTrue();
        assertThat(n.userIds()).containsExactly(B, A);
        assertThat(n.departmentIds()).containsExactly(A);
    }

    @Test
    @DisplayName("the same id may be a user and a department, but not listed twice in one kind")
    void duplicates() {
        assertThat(DocumentAccessRules.normalize(req("RESTRICTED", new PrincipalRef("USER", A), new PrincipalRef("DEPARTMENT", A))).userIds()).hasSize(1);
        assertThatThrownBy(() -> DocumentAccessRules.normalize(req("RESTRICTED", new PrincipalRef("USER", A), new PrincipalRef("USER", A))))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(field(e)).isEqualTo("principals"));
    }

    @Test
    @DisplayName("a restricted document needs a principal; an open one must not list any")
    void modeAndListMustAgree() {
        assertThatThrownBy(() -> DocumentAccessRules.normalize(req("RESTRICTED"))).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.details().get(0).message()).contains("at least one"));
        assertThatThrownBy(() -> DocumentAccessRules.normalize(req("TENANT", new PrincipalRef("USER", A)))).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(field(e)).isEqualTo("principals"));
    }

    @Test
    @DisplayName("unknown mode, missing body, bad entries and too many entries are refused")
    void invalidInput() {
        assertThatThrownBy(() -> DocumentAccessRules.normalize(req("SECRET"))).isInstanceOfSatisfying(ApiException.class, e -> assertThat(field(e)).isEqualTo("mode"));
        assertThatThrownBy(() -> DocumentAccessRules.normalize(req(null))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> DocumentAccessRules.normalize(req("tenant"))).as("case matters").isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> DocumentAccessRules.normalize(null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> DocumentAccessRules.normalize(req("RESTRICTED", new PrincipalRef("GROUP", A)))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> DocumentAccessRules.normalize(req("RESTRICTED", new PrincipalRef("USER", null)))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> DocumentAccessRules.normalize(req("RESTRICTED", new PrincipalRef(null, A)))).isInstanceOf(ApiException.class);
        List<PrincipalRef> many = new ArrayList<>();
        for (int i = 0; i < DocumentAccessRules.MAX_PRINCIPALS + 1; i++) {
            many.add(new PrincipalRef("USER", UUID.randomUUID()));
        }
        assertThatThrownBy(() -> DocumentAccessRules.normalize(new AccessRequest("RESTRICTED", many))).isInstanceOf(ApiException.class);
        List<PrincipalRef> max = many.subList(0, DocumentAccessRules.MAX_PRINCIPALS);
        assertThat(DocumentAccessRules.normalize(new AccessRequest("RESTRICTED", max)).userIds()).hasSize(DocumentAccessRules.MAX_PRINCIPALS);
    }
}
