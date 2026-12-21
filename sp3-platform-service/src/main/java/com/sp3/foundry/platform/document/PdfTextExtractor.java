package com.sp3.foundry.platform.document;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

/**
 * PDF text with Apache PDFBox (decision E-03). One segment per page, so every chunk keeps its page number. Encrypted
 * and damaged files fail with EXTRACTION_FAILED. A PDF without a text layer (a scan) fails with NO_TEXT_EXTRACTED,
 * because OCR is out of scope (E-02).
 */
final class PdfTextExtractor implements TextExtractor {

    private final int maxPages;
    private final int maxChars;

    PdfTextExtractor(int maxPages, int maxChars) {
        this.maxPages = maxPages;
        this.maxChars = maxChars;
    }

    @Override
    public boolean supports(DetectedType type) {
        return type == DetectedType.PDF;
    }

    @Override
    public ExtractionResult extract(InputStream in, long maxBytes) throws IOException, ExtractionException {
        byte[] bytes = in.readNBytes((int) Math.min(maxBytes + 1, Integer.MAX_VALUE - 8));
        if (bytes.length > maxBytes) {
            throw new ExtractionException(ExtractionException.FAILED, "File larger than the limit", null);
        }
        try (PDDocument document = Loader.loadPDF(bytes)) {
            if (document.isEncrypted()) {
                throw new ExtractionException(ExtractionException.FAILED, "The PDF is encrypted", null);
            }
            int pages = document.getNumberOfPages();
            if (pages > maxPages) {
                throw new ExtractionException(ExtractionException.FAILED, "The PDF has more than " + maxPages + " pages", null);
            }
            PDFTextStripper stripper = new PDFTextStripper();
            List<ExtractedSegment> segments = new ArrayList<>();
            long total = 0;
            for (int page = 1; page <= pages; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String text = stripper.getText(document);
                if (text != null && !text.isBlank()) {
                    total += text.length();
                    if (total > maxChars) {
                        throw new ExtractionException(ExtractionException.FAILED, "The extracted text exceeds the limit", null);
                    }
                    segments.add(new ExtractedSegment(page, null, text));
                }
            }
            if (segments.isEmpty()) {
                throw new ExtractionException(ExtractionException.NO_TEXT, "The PDF has no text layer", null);
            }
            return new ExtractionResult(segments, pages);
        } catch (IOException e) {
            throw new ExtractionException(ExtractionException.FAILED, "The PDF could not be read", e);
        }
    }
}
