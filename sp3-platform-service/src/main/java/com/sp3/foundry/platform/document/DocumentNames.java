package com.sp3.foundry.platform.document;

import com.sp3.foundry.platform.common.api.FieldIssue;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/**
 * Cleans the file name that a browser sends. Only the last path segment is kept (some browsers send a full path), the
 * name is normalised to NFC and trimmed. The result never contains a path separator or control character, as the
 * database also requires. The name is shown to users but never used as a storage path.
 */
final class DocumentNames {

    static final int MAX = 255;

    private DocumentNames() {}

    static String clean(String raw, List<FieldIssue> issues) {
        String value = raw == null ? "" : raw;
        int cut = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        if (cut >= 0) {
            value = value.substring(cut + 1);
        }
        value = Normalizer.normalize(value.strip(), Normalizer.Form.NFC);
        int length = value.codePointCount(0, value.length());
        if (length < 1 || length > MAX) {
            issues.add(new FieldIssue("file", "The file name must be between 1 and " + MAX + " characters."));
        } else if (value.equals(".") || value.equals("..")) {
            issues.add(new FieldIssue("file", "The file name is not valid."));
        } else if (value.codePoints().anyMatch(Character::isISOControl)) {
            issues.add(new FieldIssue("file", "The file name must not contain control characters."));
        }
        return value;
    }

    /** Lower-case extension without the dot, or an empty string. */
    static String extension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 || dot == fileName.length() - 1 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
