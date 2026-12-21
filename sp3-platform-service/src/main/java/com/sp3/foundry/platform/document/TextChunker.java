package com.sp3.foundry.platform.document;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Splits extracted text into chunks of about {@code size} characters (decision E-11). Paragraphs are kept together
 * where possible; a paragraph longer than the size is cut at a space. A chunk never spans two segments (pages or
 * sections), so its page number and section stay correct. The start of a chunk repeats up to {@code overlap}
 * characters of the previous chunk of the same segment, starting at a word boundary. No chunk is longer than
 * {@code size}, and none is empty.
 */
final class TextChunker {

    record Chunk(String content, Integer page, String section) {}

    private static final Pattern PARAGRAPH_BREAK = Pattern.compile("\\n[ \\t]*\\n+");
    private static final Pattern BLANKS = Pattern.compile("[ \\t\\u00A0\\f]+");

    private TextChunker() {}

    static List<Chunk> chunk(List<ExtractedSegment> segments, int size, int overlap) {
        List<Chunk> out = new ArrayList<>();
        for (ExtractedSegment segment : segments) {
            chunkSegment(segment, size, overlap, out);
        }
        return out;
    }

    private static void chunkSegment(ExtractedSegment segment, int size, int overlap, List<Chunk> out) {
        String text = segment.text().replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder current = new StringBuilder();
        for (String raw : PARAGRAPH_BREAK.split(text)) {
            String paragraph = BLANKS.matcher(raw).replaceAll(" ").lines().map(String::strip).filter(l -> !l.isEmpty())
                    .reduce((a, b) -> a + "\n" + b).orElse("");
            if (paragraph.isEmpty()) {
                continue;
            }
            // pieces of a long paragraph leave room for the overlap of the chunk that follows
            int limit = paragraph.length() > size ? size - overlap - 2 : size;
            for (String piece : split(paragraph, limit)) {
                if (current.length() == 0) {
                    current.append(piece);
                } else if (current.length() + 2 + piece.length() <= size) {
                    current.append("\n\n").append(piece);
                } else {
                    String finished = current.toString();
                    out.add(new Chunk(finished, segment.page(), segment.section()));
                    current.setLength(0);
                    String tail = tail(finished, overlap, size - piece.length() - 2);
                    if (!tail.isEmpty()) {
                        current.append(tail).append("\n\n");
                    }
                    current.append(piece);
                }
            }
        }
        if (current.length() > 0) {
            out.add(new Chunk(current.toString(), segment.page(), segment.section()));
        }
    }

    /** Cuts an over-long paragraph into pieces of at most {@code size} characters, at whitespace when there is any. */
    private static List<String> split(String paragraph, int size) {
        List<String> pieces = new ArrayList<>();
        String rest = paragraph;
        while (rest.length() > size) {
            int cut = size;
            for (int i = size; i > size / 2; i--) {
                if (Character.isWhitespace(rest.charAt(i))) {
                    cut = i;
                    break;
                }
            }
            if (cut == size && Character.isLowSurrogate(rest.charAt(cut))) {
                cut--;
            }
            String head = rest.substring(0, cut).strip();
            if (!head.isEmpty()) {
                pieces.add(head);
            }
            rest = rest.substring(cut).strip();
        }
        if (!rest.isEmpty()) {
            pieces.add(rest);
        }
        return pieces;
    }

    /** The last {@code overlap} characters (at most {@code room}) beginning at a word boundary, or an empty string. */
    private static String tail(String previous, int overlap, int room) {
        int wanted = Math.min(overlap, room);
        if (wanted <= 0 || previous.length() <= wanted) {
            return "";
        }
        int start = previous.length() - wanted;
        while (start < previous.length() && !Character.isWhitespace(previous.charAt(start - 1))) {
            start++;
        }
        return start >= previous.length() ? "" : previous.substring(start).strip();
    }
}
