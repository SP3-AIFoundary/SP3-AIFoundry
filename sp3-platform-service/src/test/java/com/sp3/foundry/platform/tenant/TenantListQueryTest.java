package com.sp3.foundry.platform.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sp3.foundry.platform.common.error.ApiException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Sort;

class TenantListQueryTest {

    @Test
    void defaultsAreApplied() {
        TenantListQuery q = TenantListQuery.of(null, null, null, null, null, null, null);
        assertThat(q.page()).isZero();
        assertThat(q.size()).isEqualTo(20);
        assertThat(q.sort().getOrderFor("createdAt").getDirection()).isEqualTo(Sort.Direction.DESC);
        assertThat(q.sort().getOrderFor("id")).isNotNull(); // deterministic tie-breaker
    }

    @Test
    void rejectsOversizedPageAndNegativePage() {
        assertThatThrownBy(() -> TenantListQuery.of(-1, 101, null, null, null, null, null))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).details()).extracting("field")
                        .contains("page", "size"));
    }

    @Test
    void rejectsZeroSize() {
        assertThatThrownBy(() -> TenantListQuery.of(0, 0, null, null, null, null, null))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void rejectsSortFieldsOutsideTheAllowList() {
        for (String bad : List.of("password,asc", "tenant_id,asc", "version", "name;drop table x,asc", "id")) {
            assertThatThrownBy(() -> TenantListQuery.of(0, 20, List.of(bad), null, null, null, null))
                    .as(bad)
                    .isInstanceOf(ApiException.class);
        }
    }

    @Test
    void rejectsBadSortDirectionAndTooManySortFields() {
        assertThatThrownBy(() -> TenantListQuery.of(0, 20, List.of("name,sideways"), null, null, null, null))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> TenantListQuery.of(0, 20,
                List.of("name", "slug", "status", "createdAt"), null, null, null, null))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void acceptsAllowedSorts() {
        TenantListQuery q = TenantListQuery.of(0, 20, List.of("name,asc", "createdAt,desc"), null, null, null, null);
        assertThat(q.sort().getOrderFor("name").getDirection()).isEqualTo(Sort.Direction.ASC);
        assertThat(q.sort().getOrderFor("createdAt").getDirection()).isEqualTo(Sort.Direction.DESC);
    }

    @Test
    void rejectsInvertedDateRangeAndOverlongSearch() {
        Instant now = Instant.now();
        assertThatThrownBy(() -> TenantListQuery.of(0, 20, null, null, null, now, now.minusSeconds(1)))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> TenantListQuery.of(0, 20, null, null, "x".repeat(101), null, null))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void blankSearchIsTreatedAsNoSearch() {
        assertThat(TenantListQuery.of(0, 20, null, null, "   ", null, null).q()).isNull();
    }

    @Test
    void likeWildcardsAreEscaped() {
        assertThat(TenantSpecifications.escapeLike("50%_off\\")).isEqualTo("50\\%\\_off\\\\");
    }
}
