package com.sp3.foundry.platform.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.error.ApiException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Unit tests of the text rules (C-08), the list filters and the If-Match parsing of the knowledge-base API. */
class KnowledgeRulesTest {

    private static String name(String raw, List<FieldIssue> issues) {
        return KnowledgeText.name(raw, issues);
    }

    @Test
    @DisplayName("name: trimmed, normalised to NFC, and valid between 1 and 200 characters")
    void nameCleaning() {
        List<FieldIssue> issues = new ArrayList<>();
        assertThat(name("  Cafe\u0301 policies \t", issues)).isEqualTo("Caf\u00e9 policies");
        assertThat(name("x".repeat(200), issues)).hasSize(200);
        assertThat(name("\uD83D\uDE00".repeat(200), issues).codePointCount(0, 400)).isEqualTo(200); // emoji count as one character
        assertThat(issues).isEmpty();
    }

    @Test
    @DisplayName("name: empty, blank, too long and control characters are refused with a message on the name field")
    void nameRefusals() {
        for (String bad : new String[] {null, "", "   ", "x".repeat(201), "a\tb", "a\nb", "a\u0000b", "a\u007fb"}) {
            List<FieldIssue> issues = new ArrayList<>();
            name(bad, issues);
            assertThat(issues).as("value %s", bad == null ? "null" : bad.length() + " chars").hasSize(1);
            assertThat(issues.get(0).field()).isEqualTo("name");
        }
    }

    @Test
    @DisplayName("description: optional, blank means none, line breaks allowed, other control characters and more than 2000 characters refused")
    void description() {
        List<FieldIssue> issues = new ArrayList<>();
        assertThat(KnowledgeText.description(null, issues)).isNull();
        assertThat(KnowledgeText.description("   ", issues)).isNull();
        assertThat(KnowledgeText.description(" first\nsecond\tthird ", issues)).isEqualTo("first\nsecond\tthird");
        assertThat(KnowledgeText.description("d".repeat(2000), issues)).hasSize(2000);
        assertThat(issues).isEmpty();

        KnowledgeText.description("d".repeat(2001), issues);
        KnowledgeText.description("bad\u0001text", issues);
        assertThat(issues).extracting(FieldIssue::field).containsExactly("description", "description");
    }

    @Test
    @DisplayName("list status filter: ACTIVE by default, ARCHIVED, ALL means no filter, anything else is refused")
    void statusFilter() {
        assertThat(KnowledgeBaseService.statusFilter(null)).isEqualTo("ACTIVE");
        assertThat(KnowledgeBaseService.statusFilter(" ")).isEqualTo("ACTIVE");
        assertThat(KnowledgeBaseService.statusFilter("ACTIVE")).isEqualTo("ACTIVE");
        assertThat(KnowledgeBaseService.statusFilter("ARCHIVED")).isEqualTo("ARCHIVED");
        assertThat(KnowledgeBaseService.statusFilter("ALL")).isNull();
        assertThatThrownBy(() -> KnowledgeBaseService.statusFilter("DELETED")).isInstanceOf(ApiException.class);
    }

    @Test
    @DisplayName("search pattern: LIKE wildcards typed by the user are escaped and the length is limited")
    void searchPattern() {
        assertThat(KnowledgeBaseService.searchPattern(null)).isNull();
        assertThat(KnowledgeBaseService.searchPattern("  ")).isNull();
        assertThat(KnowledgeBaseService.searchPattern(" 50%_off\\ ")).isEqualTo("%50\\%\\_off\\\\%");
        assertThatThrownBy(() -> KnowledgeBaseService.searchPattern("q".repeat(101))).isInstanceOf(ApiException.class);
    }

    @Test
    @DisplayName("If-Match: a quoted version is accepted; missing gives 428, malformed gives 400")
    void ifMatch() {
        assertThat(KnowledgeIfMatch.parse("\"7\"")).isEqualTo(7L);
        assertThat(KnowledgeIfMatch.etag(7)).isEqualTo("\"7\"");
        assertThatThrownBy(() -> KnowledgeIfMatch.parse(null)).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("IF_MATCH_REQUIRED"));
        assertThatThrownBy(() -> KnowledgeIfMatch.parse(" ")).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("IF_MATCH_REQUIRED"));
        for (String bad : new String[] {"7", "W/\"7\"", "\"abc\"", "\"-1\"", "*", "\"1234567890123456789012\""}) {
            assertThatThrownBy(() -> KnowledgeIfMatch.parse(bad)).as(bad).isInstanceOfSatisfying(ApiException.class,
                    e -> assertThat(e.code()).isEqualTo("INVALID_IF_MATCH"));
        }
    }
}
