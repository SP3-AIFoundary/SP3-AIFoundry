package com.sp3.foundry.platform.document;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Plain text and Markdown (UTF-8 only). Markdown headings become the section path; fenced code is not scanned for headings. */
final class PlainTextExtractor implements TextExtractor {

    private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,6})[ \\t]+(.+?)[ \\t#]*$");

    @Override
    public boolean supports(DetectedType type) {
        return type == DetectedType.TEXT || type == DetectedType.MARKDOWN;
    }

    @Override
    public ExtractionResult extract(InputStream in, long maxBytes) throws IOException, ExtractionException {
        return extract(in, maxBytes, true);
    }

    ExtractionResult extract(InputStream in, long maxBytes, boolean markdown) throws IOException, ExtractionException {
        byte[] bytes = in.readNBytes((int) Math.min(maxBytes + 1, Integer.MAX_VALUE - 8));
        if (bytes.length > maxBytes) {
            throw new ExtractionException(ExtractionException.FAILED, "File larger than the limit", null);
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new ExtractionException(ExtractionException.FAILED, "Not valid UTF-8", e);
        }
        if (text.indexOf('\0') >= 0) {
            throw new ExtractionException(ExtractionException.FAILED, "Contains NUL characters", null);
        }
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        List<ExtractedSegment> segments = markdown ? markdownSegments(text) : List.of(new ExtractedSegment(null, null, text));
        segments = segments.stream().filter(s -> !s.text().isBlank()).toList();
        if (segments.isEmpty()) {
            throw new ExtractionException(ExtractionException.NO_TEXT, "The file contains no text", null);
        }
        return new ExtractionResult(segments, null);
    }

    private static List<ExtractedSegment> markdownSegments(String text) {
        List<ExtractedSegment> out = new ArrayList<>();
        HeadingTrail trail = new HeadingTrail();
        StringBuilder current = new StringBuilder();
        String currentPath = null;
        boolean fenced = false;
        for (String line : text.split("\\R", -1)) {
            String stripped = line.stripLeading();
            if (stripped.startsWith("```") || stripped.startsWith("~~~")) {
                fenced = !fenced;
            }
            Matcher m = fenced ? null : HEADING.matcher(line);
            if (m != null && m.matches()) {
                out.add(new ExtractedSegment(null, currentPath, current.toString()));
                current.setLength(0);
                trail.enter(m.group(1).length(), m.group(2));
                currentPath = trail.path();
            }
            current.append(line).append('\n');
        }
        out.add(new ExtractedSegment(null, currentPath, current.toString()));
        return out;
    }
}
