package com.sp3.foundry.platform.document;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

/**
 * DOCX text with Apache POI (decision E-03). Paragraphs and table cells in reading order; paragraphs in a "Heading n"
 * style start a new section whose path is kept on the chunks. DOCX has no reliable page numbers, so none are stored.
 * POI's own limits against compression bombs stay active; any failure becomes EXTRACTION_FAILED.
 */
final class DocxTextExtractor implements TextExtractor {

    private static final Pattern HEADING_STYLE = Pattern.compile("(?i)^heading\\s*([1-9])$");

    private final int maxChars;

    DocxTextExtractor(int maxChars) {
        this.maxChars = maxChars;
    }

    @Override
    public boolean supports(DetectedType type) {
        return type == DetectedType.DOCX;
    }

    @Override
    public ExtractionResult extract(InputStream in, long maxBytes) throws IOException, ExtractionException {
        byte[] bytes = in.readNBytes((int) Math.min(maxBytes + 1, Integer.MAX_VALUE - 8));
        if (bytes.length > maxBytes) {
            throw new ExtractionException(ExtractionException.FAILED, "File larger than the limit", null);
        }
        List<ExtractedSegment> segments = new ArrayList<>();
        try (XWPFDocument document = new XWPFDocument(new java.io.ByteArrayInputStream(bytes))) {
            HeadingTrail trail = new HeadingTrail();
            StringBuilder current = new StringBuilder();
            String[] path = {null};
            long[] total = {0};
            for (IBodyElement element : document.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    String text = paragraph.getText();
                    Matcher heading = headingOf(paragraph);
                    if (heading != null && text != null && !text.isBlank()) {
                        flush(segments, path[0], current);
                        trail.enter(Integer.parseInt(heading.group(1)), text);
                        path[0] = trail.path();
                    }
                    append(current, text, total);
                } else if (element instanceof XWPFTable table) {
                    for (XWPFTableRow row : table.getRows()) {
                        List<String> cells = new ArrayList<>();
                        for (XWPFTableCell cell : row.getTableCells()) {
                            String text = cell.getText();
                            if (text != null && !text.isBlank()) {
                                cells.add(text.strip().replaceAll("\\s+", " "));
                            }
                        }
                        append(current, String.join(" | ", cells), total);
                    }
                }
                if (total[0] > maxChars) {
                    throw new ExtractionException(ExtractionException.FAILED, "The extracted text exceeds the limit", null);
                }
            }
            flush(segments, path[0], current);
        } catch (ExtractionException e) {
            throw e;
        } catch (Exception e) {
            throw new ExtractionException(ExtractionException.FAILED, "The DOCX file could not be read", e);
        }
        if (segments.isEmpty()) {
            throw new ExtractionException(ExtractionException.NO_TEXT, "The document contains no text", null);
        }
        return new ExtractionResult(segments, null);
    }

    private static Matcher headingOf(XWPFParagraph paragraph) {
        String style = paragraph.getStyle();
        if (style == null) {
            return null;
        }
        Matcher m = HEADING_STYLE.matcher(style);
        return m.matches() ? m : null;
    }

    private static void append(StringBuilder current, String text, long[] total) {
        if (text != null && !text.isBlank()) {
            current.append(text.strip()).append("\n\n");
            total[0] += text.length();
        }
    }

    private static void flush(List<ExtractedSegment> segments, String path, StringBuilder current) {
        if (!current.toString().isBlank()) {
            segments.add(new ExtractedSegment(null, path, current.toString()));
        }
        current.setLength(0);
    }
}
