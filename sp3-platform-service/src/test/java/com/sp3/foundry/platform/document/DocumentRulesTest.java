package com.sp3.foundry.platform.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sp3.foundry.platform.common.api.FieldIssue;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests of the document rules that need no database: names, file type detection, chunking, extraction and local storage. */
class DocumentRulesTest {

    private static ByteArrayIOStream stream(byte[] bytes) {
        return new ByteArrayIOStream(bytes);
    }

    /** Small alias to keep the call sites short. */
    private static final class ByteArrayIOStream extends ByteArrayInputStream {
        ByteArrayIOStream(byte[] bytes) {
            super(bytes);
        }
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    // ---- names ---------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("file names: only the last path segment is kept; empty, dot-dot, control characters and over-long names are refused")
    void fileNames() {
        List<FieldIssue> issues = new ArrayList<>();
        assertThat(DocumentNames.clean("C:\\Users\\x\\My Manual.PDF", issues)).isEqualTo("My Manual.PDF");
        assertThat(DocumentNames.clean("../../etc/passwd.txt", issues)).isEqualTo("passwd.txt");
        assertThat(DocumentNames.clean("  Caf\u00e9.txt ", issues)).isEqualTo("Caf\u00e9.txt");
        assertThat(DocumentNames.clean("Cafe\u0301.txt", issues)).isEqualTo("Caf\u00e9.txt");
        assertThat(issues).isEmpty();
        for (String bad : new String[] {null, "", "   ", "..", "a\u0001b.txt", "x".repeat(256)}) {
            List<FieldIssue> one = new ArrayList<>();
            DocumentNames.clean(bad, one);
            assertThat(one).as("name %s", bad == null ? "null" : bad.length() > 20 ? "long" : bad).hasSize(1);
        }
        assertThat(DocumentNames.extension("a.b.MD")).isEqualTo("md");
        assertThat(DocumentNames.extension("noext")).isEmpty();
        assertThat(DocumentNames.extension("trailing.")).isEmpty();
    }

    // ---- file type detection ---------------------------------------------------------------------------------------

    @Test
    @DisplayName("file types: decided by content and extension together; renamed programs, archives and binary files are refused")
    void fileTypes() throws IOException {
        assertThat(FileTypeDetector.detect(stream(utf8("%PDF-1.7\n...")), "pdf")).contains(DetectedType.PDF);
        assertThat(FileTypeDetector.detect(stream(utf8("MZ program")), "pdf")).isEmpty();
        assertThat(FileTypeDetector.detect(stream(utf8("hello \u00e4\u00f6\u00fc")), "txt")).contains(DetectedType.TEXT);
        assertThat(FileTypeDetector.detect(stream(utf8("# Title")), "md")).contains(DetectedType.MARKDOWN);
        assertThat(FileTypeDetector.detect(stream(utf8("# Title")), "markdown")).contains(DetectedType.MARKDOWN);
        assertThat(FileTypeDetector.detect(stream(new byte[] {'a', 0, 'b'}), "txt")).isEmpty();
        assertThat(FileTypeDetector.detect(stream(new byte[] {(byte) 0xff, (byte) 0xfe, 'a'}), "txt")).isEmpty();
        assertThat(FileTypeDetector.detect(stream(new byte[0]), "txt")).isEmpty();
        assertThat(FileTypeDetector.detect(stream(utf8("x")), "exe")).isEmpty();
        assertThat(FileTypeDetector.detect(stream(zip("[Content_Types].xml", "word/document.xml")), "docx")).contains(DetectedType.DOCX);
        assertThat(FileTypeDetector.detect(stream(zip("evil.exe")), "docx")).isEmpty();
        assertThat(FileTypeDetector.detect(stream(zip("[Content_Types].xml")), "pdf")).isEmpty();
    }

    private static byte[] zip(String... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            for (String e : entries) {
                z.putNextEntry(new ZipEntry(e));
                z.write(utf8("<x/>"));
                z.closeEntry();
            }
        }
        return out.toByteArray();
    }

    // ---- chunking ------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("chunking: no chunk is empty or longer than the size, page and section are kept, chunks overlap inside a segment and never span two segments")
    void chunking() {
        String paragraph = "Sentence number is here. ".repeat(120).strip();
        var chunks = TextChunker.chunk(List.of(new ExtractedSegment(3, "A > B", paragraph + "\n\n" + paragraph + "\n\nShort one.")), 1000, 150);
        assertThat(chunks.size()).isGreaterThanOrEqualTo(4);
        assertThat(chunks).allSatisfy(c -> {
            assertThat(c.content()).isNotBlank().hasSizeLessThanOrEqualTo(1000);
            assertThat(c.page()).isEqualTo(3);
            assertThat(c.section()).isEqualTo("A > B");
        });
        long overlapping = 0;
        for (int i = 1; i < chunks.size(); i++) {
            String head = chunks.get(i).content().split("\n\n")[0];
            if (chunks.get(i - 1).content().contains(head)) {
                overlapping++;
            }
        }
        assertThat(overlapping).isGreaterThanOrEqualTo(chunks.size() - 2);

        var pages = TextChunker.chunk(List.of(new ExtractedSegment(1, null, "Page one text."), new ExtractedSegment(2, null, "Page two text.")), 1000, 150);
        assertThat(pages).hasSize(2);
        assertThat(pages.get(1).content()).doesNotContain("one");

        assertThat(TextChunker.chunk(List.of(new ExtractedSegment(null, null, "x".repeat(2500))), 1000, 150))
                .hasSize(3).allSatisfy(c -> assertThat(c.content()).hasSizeLessThanOrEqualTo(1000));
        assertThat(TextChunker.chunk(List.of(new ExtractedSegment(null, null, "  \n\n \t ")), 1000, 150)).isEmpty();
        assertThat(TextChunker.chunk(List.of(new ExtractedSegment(null, null, "\ud83d\ude00".repeat(1500))), 1000, 150))
                .allSatisfy(c -> {
                    assertThat(c.content()).hasSizeLessThanOrEqualTo(1000);
                    assertThat(Character.isLowSurrogate(c.content().charAt(0))).isFalse();
                });
    }

    // ---- extraction ----------------------------------------------------------------------------------------------

    @Test
    @DisplayName("text extraction: BOM removed, Markdown headings give section paths and fenced code is not scanned, bad input has safe codes")
    void textExtraction() throws Exception {
        PlainTextExtractor extractor = new PlainTextExtractor();
        var result = extractor.extract(stream(utf8("\uFEFF# Title\nintro\n\n## Part\n```\n# not heading\n```\ntext")), 1000);
        assertThat(result.segments()).hasSize(2);
        assertThat(result.segments().get(0).section()).isEqualTo("Title");
        assertThat(result.segments().get(1).section()).isEqualTo("Title > Part");
        assertThat(result.segments().get(1).text()).contains("# not heading");

        var plain = extractor.extract(stream(utf8("# not a heading in a text file")), 1000, false);
        assertThat(plain.segments()).hasSize(1);
        assertThat(plain.segments().get(0).section()).isNull();

        assertThatThrownBy(() -> extractor.extract(stream(utf8("   \n")), 1000)).isInstanceOfSatisfying(ExtractionException.class,
                e -> assertThat(e.code()).isEqualTo("NO_TEXT_EXTRACTED"));
        assertThatThrownBy(() -> extractor.extract(stream(new byte[] {(byte) 0xc3, 0x28}), 1000)).isInstanceOfSatisfying(ExtractionException.class,
                e -> assertThat(e.code()).isEqualTo("EXTRACTION_FAILED"));
        assertThatThrownBy(() -> extractor.extract(stream(utf8("abcdef")), 3)).isInstanceOfSatisfying(ExtractionException.class,
                e -> assertThat(e.code()).isEqualTo("EXTRACTION_FAILED"));
    }

    @Test
    @DisplayName("PDF extraction: text per page; a PDF without text, an encrypted-or-damaged file and too many pages fail with safe codes")
    void pdfExtraction() throws Exception {
        PdfTextExtractor extractor = new PdfTextExtractor(3, 1_000_000);
        var result = extractor.extract(stream(pdf("Alpha page", "Beta page")), 1_000_000);
        assertThat(result.pageCount()).isEqualTo(2);
        assertThat(result.segments()).extracting(ExtractedSegment::page).containsExactly(1, 2);
        assertThat(result.segments().get(1).text()).contains("Beta page");

        assertThatThrownBy(() -> extractor.extract(stream(pdf("")), 1_000_000)).isInstanceOfSatisfying(ExtractionException.class,
                e -> assertThat(e.code()).isEqualTo("NO_TEXT_EXTRACTED"));
        assertThatThrownBy(() -> extractor.extract(stream(utf8("%PDF-1.4 this is not really a pdf")), 1_000_000)).isInstanceOfSatisfying(ExtractionException.class,
                e -> assertThat(e.code()).isEqualTo("EXTRACTION_FAILED"));
        assertThatThrownBy(() -> extractor.extract(stream(pdf("1", "2", "3", "4")), 1_000_000)).isInstanceOfSatisfying(ExtractionException.class,
                e -> assertThat(e.code()).isEqualTo("EXTRACTION_FAILED"));
        assertThatThrownBy(() -> new PdfTextExtractor(10, 5).extract(stream(pdf("Alpha page")), 1_000_000)).isInstanceOfSatisfying(ExtractionException.class,
                e -> assertThat(e.code()).isEqualTo("EXTRACTION_FAILED"));
    }

    @Test
    @DisplayName("DOCX extraction: headings start sections, table cells are included; an empty or damaged file fails with a safe code")
    void docxExtraction() throws Exception {
        DocxTextExtractor extractor = new DocxTextExtractor(1_000_000);
        var result = extractor.extract(stream(docx("Intro", "Body text.")), 1_000_000);
        assertThat(result.segments()).hasSize(1);
        assertThat(result.segments().get(0).section()).isEqualTo("Intro");
        assertThat(result.segments().get(0).text()).contains("Body text.").contains("Cell A | Cell B");

        try (XWPFDocument empty = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            empty.write(out);
            assertThatThrownBy(() -> extractor.extract(stream(out.toByteArray()), 1_000_000)).isInstanceOfSatisfying(ExtractionException.class,
                    e -> assertThat(e.code()).isEqualTo("NO_TEXT_EXTRACTED"));
        }
        assertThatThrownBy(() -> extractor.extract(stream(zip("[Content_Types].xml")), 1_000_000)).isInstanceOfSatisfying(ExtractionException.class,
                e -> assertThat(e.code()).isEqualTo("EXTRACTION_FAILED"));
    }

    /** The files that POI and PDFBox write must pass the same type check an upload goes through. */
    @Test
    @DisplayName("generated PDF and DOCX files are recognised by the file type check")
    void generatedFilesAreRecognised() throws Exception {
        assertThat(FileTypeDetector.detect(stream(pdf("x")), "pdf")).contains(DetectedType.PDF);
        assertThat(FileTypeDetector.detect(stream(docx("H", "b")), "docx")).contains(DetectedType.DOCX);
    }

    private static byte[] pdf(String... pages) throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String text : pages) {
                PDPage page = new PDPage();
                doc.addPage(page);
                if (!text.isEmpty()) {
                    try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                        cs.beginText();
                        cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                        cs.newLineAtOffset(50, 700);
                        cs.showText(text);
                        cs.endText();
                    }
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] docx(String heading, String body) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph h = doc.createParagraph();
            h.setStyle("Heading1");
            h.createRun().setText(heading);
            doc.createParagraph().createRun().setText(body);
            var table = doc.createTable(1, 2);
            table.getRow(0).getCell(0).setText("Cell A");
            table.getRow(0).getCell(1).setText("Cell B");
            doc.write(out);
            return out.toByteArray();
        }
    }

    // ---- local storage -------------------------------------------------------------------------------------------

    @Test
    @DisplayName("local storage: random tenant-scoped keys, size limit while streaming, hash, delete, and keys that try to leave the folder are refused")
    void localStorage(@TempDir Path root) throws IOException {
        LocalDiskDocumentStorage storage = new LocalDiskDocumentStorage(root);
        UUID tenant = UUID.randomUUID();
        StoredObject a = storage.put(tenant, stream(utf8("hello")), 100);
        StoredObject b = storage.put(tenant, stream(utf8("hello")), 100);
        assertThat(a.objectKey()).startsWith("tenants/" + tenant + "/").isNotEqualTo(b.objectKey());
        assertThat(a.sizeBytes()).isEqualTo(5);
        assertThat(a.sha256()).isEqualTo("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824");
        try (var in = storage.open(a.objectKey())) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("hello");
        }

        assertThatThrownBy(() -> storage.put(tenant, stream(new byte[11]), 10)).isInstanceOf(StorageTooLargeException.class);
        try (var files = Files.walk(root.resolve("tenants").resolve(tenant.toString()))) {
            assertThat(files.filter(Files::isRegularFile).count()).as("the partial upload is removed").isEqualTo(2);
        }

        for (String bad : new String[] {"../../etc/passwd", "tenants/" + tenant + "/../../x", "tenants/" + tenant + "/not-a-uuid", "/etc/passwd", "", null}) {
            assertThatThrownBy(() -> storage.open(bad)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> storage.delete(bad)).isInstanceOf(IOException.class);
        }
        storage.delete(a.objectKey());
        storage.delete(a.objectKey());
        assertThatThrownBy(() -> storage.open(a.objectKey())).isInstanceOf(IOException.class);
    }

    // ---- settings ------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("settings: defaults match the approved decisions and out-of-range values stop the start-up")
    void settings() {
        DocumentProperties d = new DocumentProperties(null, null, null, null, null, null, null, null, null, null, null, null);
        assertThat(d.maxFileBytes()).isEqualTo(25L * 1024 * 1024);
        assertThat(d.maxDocumentsPerTenant()).isEqualTo(1000);
        assertThat(d.maxBytesPerTenant()).isEqualTo(5L * 1024 * 1024 * 1024);
        assertThat(d.chunkSize()).isEqualTo(1000);
        assertThat(d.chunkOverlap()).isEqualTo(150);
        assertThat(d.localStorageDir()).isEmpty();
        assertThat(d.workerEnabled()).isTrue();
        assertThatThrownBy(() -> new DocumentProperties(200L * 1024 * 1024, null, null, null, null, null, null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DocumentProperties(null, null, null, null, null, null, null, null, 1000, 600, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
