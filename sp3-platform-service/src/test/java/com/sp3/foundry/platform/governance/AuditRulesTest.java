package com.sp3.foundry.platform.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.AuditDtos.AuditEntry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AuditRulesTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-31T10:00:00Z"), ZoneOffset.UTC);

    @Test
    @DisplayName("default period is the last 7 days; at most 92 days; from must be before to")
    void period() {
        AuditFilter f = AuditFilter.of(CLOCK, null, null, null, null, null, null, null, null);
        assertThat(f.to()).isEqualTo(Instant.parse("2026-12-31T10:00:00Z"));
        assertThat(f.from()).isEqualTo(Instant.parse("2026-12-24T10:00:00Z"));
        Instant to = Instant.parse("2026-12-01T00:00:00Z");
        assertThat(AuditFilter.of(CLOCK, to.minus(AuditFilter.MAX_PERIOD), to, null, null, null, null, null, null)).isNotNull();
        assertThatThrownBy(() -> AuditFilter.of(CLOCK, to.minus(AuditFilter.MAX_PERIOD).minusSeconds(1), to, null, null, null, null, null, null))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> AuditFilter.of(CLOCK, to, to, null, null, null, null, null, null)).isInstanceOf(ApiException.class);
    }

    @Test
    @DisplayName("text filters are shape-checked")
    void shapes() {
        assertThat(AuditFilter.of(CLOCK, null, null, " DOCUMENT_ARCHIVED ", null, "DOCUMENT", "abc-123", "DENIED", null).action()).isEqualTo("DOCUMENT_ARCHIVED");
        for (String bad : new String[] {"lower", "A B", "A'; DROP", "A".repeat(61)}) {
            assertThatThrownBy(() -> AuditFilter.of(CLOCK, null, null, bad, null, null, null, null, null)).isInstanceOf(ApiException.class);
        }
        assertThatThrownBy(() -> AuditFilter.of(CLOCK, null, null, null, null, null, "a b", null, null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> AuditFilter.of(CLOCK, null, null, null, null, null, null, "MAYBE", null)).isInstanceOf(ApiException.class);
        assertThat(AuditFilter.of(CLOCK, null, null, "  ", null, "  ", null, null, null).action()).isNull();
    }

    @Test
    @DisplayName("the action catalogue is sorted, has no duplicates and contains what EPIC-11 itself writes")
    void catalogue() {
        List<String> sorted = new ArrayList<>(AuditActions.ALL);
        sorted.sort(String::compareTo);
        assertThat(AuditActions.ALL).isEqualTo(sorted);
        assertThat(new HashSet<>(AuditActions.ALL)).hasSameSizeAs(AuditActions.ALL);
        assertThat(AuditActions.ALL).contains(AuditActions.AUDIT_EXPORTED, AuditActions.AUDIT_VIEWED_BY_PLATFORM, AuditActions.ACCESS_DENIED,
                AuditActions.LEGAL_HOLD_PLACED, AuditActions.LEGAL_HOLD_LIFTED, AuditActions.RETENTION_POLICY_CHANGED,
                AuditActions.RETENTION_BOUNDS_CHANGED, AuditActions.RETENTION_PURGE_RUN, AuditActions.DOCUMENT_DELETED, AuditActions.HOUSEKEEPING_RUN);
    }

    @Test
    @DisplayName("cursor round-trips and rejects garbage")
    void cursor() {
        UUID id = UUID.randomUUID();
        Instant at = Instant.parse("2026-12-31T09:59:59.123456Z");
        AuditQueryService.Cursor c = AuditQueryService.Cursor.parse(AuditQueryService.Cursor.encode(at, id));
        assertThat(c.at()).isEqualTo(at);
        assertThat(c.id()).isEqualTo(id);
        assertThat(AuditQueryService.Cursor.parse(null)).isNull();
        assertThatThrownBy(() -> AuditQueryService.Cursor.parse("garbage")).isInstanceOf(ApiException.class);
    }

    @Test
    @DisplayName("CSV: quoting, byte-order mark and protection against spreadsheet formulas")
    void csv() {
        assertThat(AuditCsv.cell("plain")).isEqualTo("plain");
        assertThat(AuditCsv.cell("a,b")).isEqualTo("\"a,b\"");
        assertThat(AuditCsv.cell("say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"");
        assertThat(AuditCsv.cell("=1+1")).isEqualTo("'=1+1");
        assertThat(AuditCsv.cell("@SUM(A1)")).isEqualTo("'@SUM(A1)");
        assertThat(AuditCsv.cell("-5")).isEqualTo("'-5");
        assertThat(AuditCsv.cell(null)).isEmpty();
        AuditEntry e = new AuditEntry(UUID.randomUUID(), Instant.parse("2026-12-31T10:00:00Z"), null, null, "=cmd", "USER", "X", "T", "1", "SUCCESS",
                Map.of("a", 1), "trace");
        String csv = new String(AuditCsv.write(List.of(e), new ObjectMapper()), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFFoccurredAt,").contains("'=cmd").contains("\"{\"\"a\"\":1}\"").endsWith("\r\n");
    }

    @Test
    @DisplayName("legal hold reason: required, trimmed, at most 500 characters, no control characters")
    void reason() {
        assertThat(GovernanceService.reason("  Case 12  ")).isEqualTo("Case 12");
        for (String bad : new String[] {null, "", "   ", "x".repeat(501), "line\nbreak", "tab\there"}) {
            assertThatThrownBy(() -> GovernanceService.reason(bad)).isInstanceOf(ApiException.class);
        }
    }

    @Test
    @DisplayName("refused attempts are recorded only for sensitive endpoints")
    void sensitivePaths() {
        assertThat(AccessDeniedAuditor.sensitive("/api/v1/platform/tenants", "GET")).isTrue();
        assertThat(AccessDeniedAuditor.sensitive("/api/v1/audit-logs/export", "GET")).isTrue();
        assertThat(AccessDeniedAuditor.sensitive("/api/v1/governance/legal-hold", "PUT")).isTrue();
        assertThat(AccessDeniedAuditor.sensitive("/api/v1/documents/1", "DELETE")).isTrue();
        assertThat(AccessDeniedAuditor.sensitive("/api/v1/documents/1", "GET")).isFalse();
        assertThat(AccessDeniedAuditor.sensitive("/api/v1/knowledge-bases", "POST")).isFalse();
    }
}
