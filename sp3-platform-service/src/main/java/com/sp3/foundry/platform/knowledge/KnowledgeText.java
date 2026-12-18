package com.sp3.foundry.platform.knowledge;

import com.sp3.foundry.platform.common.api.FieldIssue;
import java.text.Normalizer;
import java.util.List;

/**
 * Cleans and checks the free-text fields of a knowledge base (decision C-08). The database repeats the same limits
 * as constraints, so these checks exist to give the user a precise message rather than a generic failure.
 */
final class KnowledgeText {

    static final int NAME_MAX = 200;
    static final int DESCRIPTION_MAX = 2000;

    private KnowledgeText() {}

    /** Trims, normalises to NFC and checks length and control characters. Returns the cleaned value (maybe invalid). */
    static String name(String raw, List<FieldIssue> issues) {
        String value = raw == null ? "" : Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
        int length = value.codePointCount(0, value.length());
        if (length < 1 || length > NAME_MAX) {
            issues.add(new FieldIssue("name", "Must be between 1 and " + NAME_MAX + " characters."));
        } else if (value.codePoints().anyMatch(Character::isISOControl)) {
            issues.add(new FieldIssue("name", "Must not contain control characters or line breaks."));
        }
        return value;
    }

    /** Returns the cleaned description, or null when there is none. New lines and tabs are allowed. */
    static String description(String raw, List<FieldIssue> issues) {
        if (raw == null) {
            return null;
        }
        String value = Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
        if (value.isEmpty()) {
            return null;
        }
        if (value.codePointCount(0, value.length()) > DESCRIPTION_MAX) {
            issues.add(new FieldIssue("description", "Must be at most " + DESCRIPTION_MAX + " characters."));
        } else if (value.codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t')) {
            issues.add(new FieldIssue("description", "Must not contain control characters."));
        }
        return value;
    }
}
