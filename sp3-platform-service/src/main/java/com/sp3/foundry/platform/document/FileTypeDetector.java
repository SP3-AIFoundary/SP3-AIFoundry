package com.sp3.foundry.platform.document;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipInputStream;

/**
 * Decides the type of an upload from its content (file signature), never from the browser's MIME type. The extension
 * must agree with the content, so a renamed program or archive is refused. The check is deliberately cheap: it reads
 * only the first 8 KB. The extraction step validates the whole file again and fails with a safe error code.
 */
final class FileTypeDetector {

    private static final int HEAD = 8192;
    private static final byte[] PDF_MAGIC = "%PDF-".getBytes(StandardCharsets.US_ASCII);
    private static final Set<String> DOCX_FIRST_ENTRIES = Set.of("[Content_Types].xml", "_rels/.rels");

    private FileTypeDetector() {}

    static Optional<DetectedType> detect(InputStream stored, String extension) throws IOException {
        byte[] head = stored.readNBytes(HEAD);
        if (head.length == 0) {
            return Optional.empty();
        }
        switch (extension) {
            case "pdf":
                return indexOf(head, PDF_MAGIC, 1024) >= 0 ? Optional.of(DetectedType.PDF) : Optional.empty();
            case "docx":
                return looksLikeDocx(head) ? Optional.of(DetectedType.DOCX) : Optional.empty();
            case "txt":
                return looksLikeText(head) ? Optional.of(DetectedType.TEXT) : Optional.empty();
            case "md", "markdown":
                return looksLikeText(head) ? Optional.of(DetectedType.MARKDOWN) : Optional.empty();
            default:
                return Optional.empty();
        }
    }

    private static boolean looksLikeDocx(byte[] head) {
        if (head.length < 4 || head[0] != 'P' || head[1] != 'K' || head[2] != 3 || head[3] != 4) {
            return false;
        }
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(head))) {
            var first = zip.getNextEntry();
            if (first == null) {
                return false;
            }
            String name = first.getName();
            return DOCX_FIRST_ENTRIES.contains(name) || name.startsWith("word/") || name.startsWith("docProps/");
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Valid UTF-8 (an optional BOM is fine) without NUL bytes. A multi-byte character cut by the 8 KB limit is tolerated. */
    private static boolean looksLikeText(byte[] head) {
        for (byte b : head) {
            if (b == 0) {
                return false;
            }
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        var result = decoder.decode(ByteBuffer.wrap(head), java.nio.CharBuffer.allocate(head.length + 1), head.length < HEAD);
        return !result.isError();
    }

    private static int indexOf(byte[] data, byte[] pattern, int limit) {
        int max = Math.min(data.length, limit + pattern.length) - pattern.length;
        for (int i = 0; i <= max; i++) {
            int j = 0;
            while (j < pattern.length && data[i + j] == pattern[j]) {
                j++;
            }
            if (j == pattern.length) {
                return i;
            }
        }
        return -1;
    }
}
