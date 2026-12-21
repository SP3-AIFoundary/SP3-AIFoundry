package com.sp3.foundry.platform.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sp3.foundry.platform.identity.password.PasswordService;
import com.sp3.foundry.platform.testsupport.TestDatabase;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.context.annotation.Import;

/**
 * End-to-end tests of the EPIC-05 document API against a real PostgreSQL database, the real token pipeline and the real
 * extraction libraries: permissions, upload validation by file content, size limit, quota, duplicate and name rules,
 * versions, archive and restore, processing of TXT, Markdown, PDF and DOCX into chunks, failure codes, retry and the retry
 * limit, tenant isolation and the audit trail. The ingestion worker is switched off; the tests call the processor directly so
 * the timing is deterministic. Storage is an in-memory implementation of the same interface the local-disk adapter has.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(DocumentApiIT.MemoryStorageConfig.class)
class DocumentApiIT {

    private static final TestDatabase DB = TestDatabase.create();
    private static final KeyPair KEY = generateKey();
    private static final String PASSWORD = "Correct-horse-battery-1";
    private static final String KB_BASE = "/api/v1/knowledge-bases";
    private static final String DOCS = "/api/v1/documents";
    private static final int LIMIT = 100_000;

    /** Keeps files in memory. {@code failOpens} makes the next n reads fail, to test transient storage problems. */
    static final class MemoryStorage implements DocumentStorage {
        final Map<String, byte[]> files = new ConcurrentHashMap<>();
        final AtomicInteger failOpens = new AtomicInteger();

        @Override public boolean available() { return true; }

        @Override public StoredObject put(UUID tenantId, InputStream content, long maxBytes) throws IOException {
            byte[] bytes = content.readNBytes((int) maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw new StorageTooLargeException(maxBytes);
            }
            String key = "tenants/" + tenantId + "/" + UUID.randomUUID();
            files.put(key, bytes);
            try {
                return new StoredObject(key, bytes.length, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override public InputStream open(String key) throws IOException {
            if (failOpens.get() > 0 && failOpens.getAndDecrement() > 0) {
                throw new IOException("simulated storage outage");
            }
            byte[] bytes = files.get(key);
            if (bytes == null) {
                throw new IOException("missing object");
            }
            return new ByteArrayInputStream(bytes);
        }

        @Override public void delete(String key) { files.remove(key); }
    }

    @TestConfiguration
    static class MemoryStorageConfig {
        @Bean @Primary MemoryStorage memoryStorage() { return new MemoryStorage(); }
    }

    private static KeyPair generateKey() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String pem(KeyPair pair) {
        String body = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPrivate().getEncoded());
        return "-----BEGIN PRIVATE KEY-----\n" + body + "\n-----END PRIVATE KEY-----\n";
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("SP3_DB_URL", DB::jdbcUrl);
        r.add("SP3_DB_USER", DB::appRole);
        r.add("SP3_DB_PASSWORD", DB::appPassword);
        r.add("SP3_MIGRATOR_USER", DB::adminUser);
        r.add("SP3_MIGRATOR_PASSWORD", DB::adminPassword);
        r.add("SP3_APP_ROLE", DB::appRole);
        r.add("SP3_JWT_PRIVATE_KEY", () -> pem(KEY));
        r.add("SP3_JWT_PRIVATE_KEY_FILE", () -> "");
        r.add("SP3_BOOTSTRAP_ADMIN_EMAIL", () -> "");
        r.add("SP3_BOOTSTRAP_ADMIN_PASSWORD", () -> "");
        r.add("sp3.identity.local-invitation-dir", () -> "");
        r.add("sp3.documents.worker-enabled", () -> "false");
        r.add("sp3.documents.max-file-bytes", () -> String.valueOf(LIMIT));
        r.add("sp3.documents.max-documents-per-tenant", () -> "5");
        r.add("sp3.documents.retry-backoff-seconds", () -> "600");
    }

    @Autowired MockMvc mvc;
    @Autowired MemoryStorage storage;
    @Autowired IngestionProcessor processor;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordService passwords;

    record User(UUID id, String email) {}

    record Org(UUID tenant, User owner, User admin, User member, User reviewer) {}

    // ---- fixtures -----------------------------------------------------------------------------------------------------

    private static void admin(String... statements) throws Exception {
        try (Connection c = DriverManager.getConnection(DB.jdbcUrl(), DB.adminUser(), DB.adminPassword());
             Statement st = c.createStatement()) {
            for (String sql : statements) {
                st.execute(sql);
            }
        }
    }

    /** Reads as the schema owner, which is not subject to the row-level security that the application role is. */
    private static List<String> adminRows(String sql) throws Exception {
        List<String> rows = new ArrayList<>();
        try (Connection c = DriverManager.getConnection(DB.jdbcUrl(), DB.adminUser(), DB.adminPassword());
             Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
        }
        return rows;
    }

    private static String uniq() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private UUID createUser(String email, String type) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES (?, ?, 'Test', ?, 'ACTIVE', ?)",
                id, email, type, passwords.hash(PASSWORD));
        return id;
    }

    @BeforeEach
    void seedPlatformUser() {
        Long platformUsers = jdbc.queryForObject("SELECT count(*) FROM identity.users WHERE user_type = 'PLATFORM'", Long.class);
        if (platformUsers != null && platformUsers == 0) {
            createUser("seed-" + uniq() + "@example.test", "PLATFORM");
        }
    }

    /** The queue is shared by all tests of this class: cancel what earlier tests left due, so each test sees only its own jobs. */
    @BeforeEach
    void emptyQueue() throws Exception {
        admin("UPDATE knowledge.ingestion_jobs SET status = 'CANCELLED', locked_by = NULL, lease_until = NULL, finished_at = now() "
                + "WHERE status IN ('QUEUED', 'RUNNING')");
    }

    private UUID anyPlatformUser() {
        return jdbc.queryForObject("SELECT user_id FROM identity.users WHERE user_type = 'PLATFORM' ORDER BY created_at LIMIT 1", UUID.class);
    }

    private UUID createTenant() {
        UUID id = UUID.randomUUID();
        String slug = "t" + uniq();
        jdbc.update("INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES (?, ?, ?, ?, ?, ?)",
                id, "Tenant " + slug, slug, "contact-" + slug + "@example.test", anyPlatformUser(), anyPlatformUser());
        jdbc.update("UPDATE platform.tenants SET status = 'ACTIVE' WHERE tenant_id = ?", id);
        return id;
    }

    private User tenantUser(UUID tenant, String role) throws Exception {
        String email = role.toLowerCase().replace('_', '-') + "-" + uniq() + "@example.test";
        UUID id = createUser(email, "TENANT");
        admin("INSERT INTO identity.tenant_users (tenant_id, user_id, status) VALUES ('" + tenant + "', '" + id + "', 'ACTIVE')",
                "INSERT INTO identity.user_roles (tenant_id, user_id, role_id) SELECT '" + tenant + "', '" + id
                        + "', role_id FROM identity.roles WHERE code = '" + role + "'");
        return new User(id, email);
    }

    private Org org() throws Exception {
        UUID tenant = createTenant();
        return new Org(tenant, tenantUser(tenant, "TENANT_OWNER"), tenantUser(tenant, "TENANT_ADMIN"),
                tenantUser(tenant, "TENANT_MEMBER"), tenantUser(tenant, "TENANT_REVIEWER"));
    }

    private User platformAdmin() throws Exception {
        String email = "platform-" + uniq() + "@example.test";
        UUID id = createUser(email, "PLATFORM");
        admin("INSERT INTO identity.platform_user_roles (user_id, role_id) SELECT '" + id + "', role_id FROM identity.roles WHERE code = 'PLATFORM_ADMIN'");
        return new User(id, email);
    }

    // ---- HTTP helpers -------------------------------------------------------------------------------------------------

    private String tok(User user) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", user.email(), "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("accessToken").asText();
    }


    private ResultActions getAs(String token, String path) throws Exception {
        return mvc.perform(get(path).header("Authorization", "Bearer " + token));
    }

    private ResultActions postAs(String token, String path, String ifMatch) throws Exception {
        MockHttpServletRequestBuilder b = post(path).header("Authorization", "Bearer " + token);
        if (ifMatch != null) {
            b = b.header("If-Match", ifMatch);
        }
        return mvc.perform(b);
    }

    private ResultActions upload(String token, String path, String fileName, byte[] content) throws Exception {
        return mvc.perform(multipart(path).file(new MockMultipartFile("file", fileName, "application/octet-stream", content))
                .header("Authorization", "Bearer " + token));
    }

    private JsonNode uploaded(String token, String kb, String fileName, byte[] content) throws Exception {
        return read(upload(token, KB_BASE + "/" + kb + "/documents", fileName, content).andExpect(status().isCreated()));
    }

    private String createKb(String token, String name) throws Exception {
        String body = mvc.perform(post(KB_BASE).header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", name + " " + uniq()))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("knowledgeBaseId").asText();
    }

    private JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private static String etagOf(JsonNode document) {
        return "\"" + document.get("version").asLong() + "\"";
    }

    private static byte[] text(String content) {
        return content.getBytes(StandardCharsets.UTF_8);
    }

    private static String unique(String prefix, String extension) {
        return prefix + "-" + uniq() + "." + extension;
    }

    /** Distinct content for every call, so the duplicate rule never fires by accident. */
    private static byte[] words(String topic) {
        return text(topic + " " + UUID.randomUUID() + ". " + "This sentence is repeated to give the document some length. ".repeat(5));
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

    /** Runs the processor until no job is due. */
    private int processAll() {
        int n = 0;
        while (processor.runOnce()) {
            n++;
        }
        return n;
    }

    private JsonNode detail(String token, String documentId) throws Exception {
        return read(getAs(token, DOCS + "/" + documentId).andExpect(status().isOk()));
    }

    private String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    // ---- permissions ---------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("permissions: all four tenant roles read; only owners and admins change; platform administrators and anonymous callers are refused")
    void permissionMatrix() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Permissions");
        JsonNode doc = uploaded(owner, kb, unique("perm", "txt"), words("permission"));
        String id = doc.get("documentId").asText();

        mvc.perform(get(KB_BASE + "/" + kb + "/documents")).andExpect(status().isUnauthorized());
        mvc.perform(multipart(KB_BASE + "/" + kb + "/documents").file(new MockMultipartFile("file", "a.txt", "text/plain", words("anon")))).andExpect(status().isUnauthorized());

        for (User reader : new User[] {org.owner(), org.admin(), org.member(), org.reviewer()}) {
            String t = tok(reader);
            getAs(t, KB_BASE + "/" + kb + "/documents").andExpect(status().isOk());
            getAs(t, DOCS + "/" + id).andExpect(status().isOk());
        }
        for (User refused : new User[] {org.member(), org.reviewer()}) {
            String t = tok(refused);
            upload(t, KB_BASE + "/" + kb + "/documents", unique("no", "txt"), words("no")).andExpect(status().isForbidden());
            upload(t, DOCS + "/" + id + "/versions", unique("no", "txt"), words("no")).andExpect(status().isForbidden());
            postAs(t, DOCS + "/" + id + "/retry", null).andExpect(status().isForbidden());
            postAs(t, DOCS + "/" + id + "/archive", etagOf(doc)).andExpect(status().isForbidden());
            postAs(t, DOCS + "/" + id + "/restore", etagOf(doc)).andExpect(status().isForbidden());
        }
        upload(tok(org.admin()), KB_BASE + "/" + kb + "/documents", unique("admin", "txt"), words("admin")).andExpect(status().isCreated());

        String platform = tok(platformAdmin());
        getAs(platform, KB_BASE + "/" + kb + "/documents").andExpect(status().isForbidden());
        getAs(platform, DOCS + "/" + id).andExpect(status().isForbidden());
        upload(platform, KB_BASE + "/" + kb + "/documents", unique("p", "txt"), words("p")).andExpect(status().isForbidden());

        assertThat(adminRows("SELECT count(*) FROM knowledge.documents WHERE tenant_id = '" + org.tenant() + "'")).containsExactly("2");
    }

    // ---- upload and processing -----------------------------------------------------------------------------------------

    @Test
    @DisplayName("text upload: 201 with ETag, queued, no storage details in the response; processing makes it READY with chunks; history and audit are recorded without file names")
    void uploadAndProcessText() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Text");
        String fileName = unique("handbook", "txt");
        byte[] content = text(("Paragraph one about safety. ".repeat(60)) + "\n\n" + ("Paragraph two about tools. ".repeat(60)));

        ResultActions result = upload(owner, KB_BASE + "/" + kb + "/documents", fileName, content).andExpect(status().isCreated())
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.knowledgeBaseId").value(kb))
                .andExpect(jsonPath("$.currentVersion.versionNumber").value(1))
                .andExpect(jsonPath("$.currentVersion.processingStatus").value("QUEUED"))
                .andExpect(jsonPath("$.currentVersion.scanStatus").value("NOT_SCANNED"))
                .andExpect(jsonPath("$.currentVersion.mimeType").value("text/plain"));
        String raw = result.andReturn().getResponse().getContentAsString();
        JsonNode doc = json.readTree(raw);
        assertThat(raw).doesNotContain("objectKey").doesNotContain("object_key").doesNotContain("tenants/");
        assertThat(doc.get("fileName").asText()).isEqualTo(fileName);
        assertThat(doc.get("currentVersion").get("checksumSha256").asText()).isEqualTo(sha256(content));
        assertThat(doc.get("currentVersion").get("sizeBytes").asLong()).isEqualTo(content.length);
        String id = doc.get("documentId").asText();
        result.andExpect(header().string("Location", DOCS + "/" + id));

        assertThat(processAll()).isEqualTo(1);
        JsonNode done = detail(owner, id);
        assertThat(done.get("document").get("currentVersion").get("processingStatus").asText()).isEqualTo("READY");
        int chunks = done.get("document").get("currentVersion").get("chunkCount").asInt();
        assertThat(chunks).isGreaterThanOrEqualTo(3);
        assertThat(adminRows("SELECT count(*) FROM knowledge.document_chunks WHERE document_id = '" + id + "' AND char_length(content) <= 1000"))
                .containsExactly(String.valueOf(chunks));
        assertThat(done.get("versions")).hasSize(1);
        assertThat(done.get("ingestionHistory")).hasSize(1);
        assertThat(done.get("ingestionHistory").get(0).get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(done.get("ingestionHistory").get(0).get("attemptCount").asInt()).isEqualTo(1);

        assertThat(adminRows("SELECT action FROM governance.audit_logs WHERE resource_id = '" + id + "' ORDER BY created_at, audit_id"))
                .containsExactly("DOCUMENT_UPLOADED", "INGESTION_COMPLETED");
        String details = adminRows("SELECT string_agg(details_json::text, ' ') FROM governance.audit_logs WHERE resource_id = '" + id + "'").get(0);
        assertThat(details).doesNotContain(fileName).doesNotContain("Paragraph");
    }

    @Test
    @DisplayName("markdown upload: headings become the section path of the chunks")
    void markdownSections() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Markdown");
        JsonNode doc = uploaded(owner, kb, unique("guide", "md"),
                text("# Guide " + uniq() + "\nIntroduction text.\n\n## Setup\nInstall the thing.\n\n## Usage\nUse the thing.\n"));
        processAll();
        String id = doc.get("documentId").asText();
        assertThat(detail(owner, id).get("document").get("currentVersion").get("processingStatus").asText()).isEqualTo("READY");
        assertThat(adminRows("SELECT string_agg(DISTINCT section_path, '|' ORDER BY section_path) FROM knowledge.document_chunks WHERE document_id = '" + id + "'").get(0))
                .contains("> Setup").contains("> Usage");
    }

    @Test
    @DisplayName("PDF upload: one segment per page, chunks keep their page number, page count is stored")
    void pdfProcessing() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Pdf");
        String marker = uniq();
        JsonNode doc = uploaded(owner, kb, unique("manual", "pdf"), pdf("First page " + marker, "Second page " + marker));
        assertThat(doc.get("currentVersion").get("mimeType").asText()).isEqualTo("application/pdf");
        processAll();
        String id = doc.get("documentId").asText();
        JsonNode version = detail(owner, id).get("document").get("currentVersion");
        assertThat(version.get("processingStatus").asText()).isEqualTo("READY");
        assertThat(version.get("pageCount").asInt()).isEqualTo(2);
        assertThat(adminRows("SELECT string_agg(page_number::text, ',' ORDER BY page_number) FROM knowledge.document_chunks WHERE document_id = '" + id + "'"))
                .containsExactly("1,2");
        assertThat(adminRows("SELECT content FROM knowledge.document_chunks WHERE document_id = '" + id + "' AND page_number = 2").get(0))
                .contains("Second page " + marker);
    }

    @Test
    @DisplayName("DOCX upload: headings and table cells are extracted, the heading is the section path")
    void docxProcessing() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Docx");
        String heading = "Policy " + uniq();
        JsonNode doc = uploaded(owner, kb, unique("policy", "docx"), docx(heading, "The body of the policy."));
        assertThat(doc.get("currentVersion").get("mimeType").asText()).contains("wordprocessingml");
        processAll();
        String id = doc.get("documentId").asText();
        assertThat(detail(owner, id).get("document").get("currentVersion").get("processingStatus").asText()).isEqualTo("READY");
        assertThat(adminRows("SELECT string_agg(DISTINCT section_path, '|') FROM knowledge.document_chunks WHERE document_id = '" + id + "'").get(0)).isEqualTo(heading);
        assertThat(adminRows("SELECT string_agg(content, ' ') FROM knowledge.document_chunks WHERE document_id = '" + id + "'").get(0))
                .contains("The body of the policy.").contains("Cell A | Cell B");
    }

    // ---- validation ----------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("validation: missing or empty file, unsupported extension, content that does not match the extension and the browser's MIME type is ignored; nothing stays in storage")
    void validation() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Validation");
        String path = KB_BASE + "/" + kb + "/documents";
        int before = storage.files.size();

        mvc.perform(multipart(path).header("Authorization", "Bearer " + owner)).andExpect(status().isBadRequest());
        upload(owner, path, unique("empty", "txt"), new byte[0]).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        upload(owner, path, unique("tool", "exe"), words("exe")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("UNSUPPORTED_FILE_TYPE"));
        upload(owner, path, "noextension", words("x")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("UNSUPPORTED_FILE_TYPE"));
        upload(owner, path, unique("fake", "pdf"), text("MZ this is a program, not a PDF")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_FILE_TYPE"));
        upload(owner, path, unique("binary", "txt"), new byte[] {'a', 0, 'b', 1, 2}).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_FILE_TYPE"));
        upload(owner, path, unique("zip", "docx"), new byte[] {'P', 'K', 3, 4, 0, 0, 0, 0}).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_FILE_TYPE"));
        upload(owner, path, unique("ctrl\u0001name", "txt"), words("c")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        assertThat(storage.files).hasSize(before);

        // a full path from an old browser is reduced to the file name, and the MIME type sent by the browser is not trusted
        String name = unique("report", "txt");
        JsonNode doc = uploaded(owner, kb, "C:\\Users\\someone\\Documents\\" + name, words("path"));
        assertThat(doc.get("fileName").asText()).isEqualTo(name);
        assertThat(doc.get("currentVersion").get("mimeType").asText()).isEqualTo("text/plain");
        assertThat(adminRows("SELECT count(*) FROM knowledge.documents WHERE tenant_id = '" + org.tenant() + "'")).containsExactly("1");
    }

    @Test
    @DisplayName("size limit: a file over the limit is 413 FILE_TOO_LARGE and leaves nothing behind; a file at the limit is accepted")
    void sizeLimit() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Size");
        String path = KB_BASE + "/" + kb + "/documents";
        int before = storage.files.size();
        upload(owner, path, unique("big", "txt"), new byte[LIMIT + 1]).andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.code").value("FILE_TOO_LARGE"));
        assertThat(storage.files).hasSize(before);
        byte[] atLimit = new byte[LIMIT];
        java.util.Arrays.fill(atLimit, (byte) 'a');
        uploaded(owner, kb, unique("max", "txt"), atLimit);
    }

    @Test
    @DisplayName("quota: the per-tenant document limit is enforced (409 DOCUMENT_QUOTA_EXCEEDED) and does not affect other tenants")
    void quota() throws Exception {
        Org org = org();
        Org other = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Quota");
        for (int i = 0; i < 5; i++) {
            uploaded(owner, kb, unique("q" + i, "txt"), words("quota" + i));
        }
        int before = storage.files.size();
        upload(owner, KB_BASE + "/" + kb + "/documents", unique("q6", "txt"), words("six")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOCUMENT_QUOTA_EXCEEDED"));
        assertThat(storage.files).hasSize(before);
        String otherOwner = tok(other.owner());
        uploaded(otherOwner, createKb(otherOwner, "Quota"), unique("ok", "txt"), words("other"));
    }

    // ---- duplicates, versions, archive ---------------------------------------------------------------------------------

    @Test
    @DisplayName("duplicates: same file name (ignoring case) and same content are refused per knowledge base; other knowledge bases and tenants are independent")
    void duplicates() throws Exception {
        Org org = org();
        Org other = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Duplicates");
        String kb2 = createKb(owner, "Duplicates two");
        String path = KB_BASE + "/" + kb + "/documents";
        String name = unique("same", "txt");
        byte[] content = words("same");
        uploaded(owner, kb, name, content);

        upload(owner, path, name.toUpperCase(), words("different")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_NAME_CONFLICT"));
        upload(owner, path, unique("copy", "txt"), content).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_DUPLICATE"));

        uploaded(owner, kb2, name, content);
        String otherOwner = tok(other.owner());
        uploaded(otherOwner, createKb(otherOwner, "Duplicates"), name, content);
        assertThat(adminRows("SELECT count(*) FROM knowledge.documents WHERE tenant_id = '" + org.tenant() + "'")).containsExactly("2");
    }

    @Test
    @DisplayName("versions: a new version becomes current and is processed, older versions stay; identical content is a duplicate; archived documents take no versions")
    void versions() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Versions");
        byte[] first = words("first");
        JsonNode doc = uploaded(owner, kb, unique("spec", "txt"), first);
        String id = doc.get("documentId").asText();
        processAll();

        upload(owner, DOCS + "/" + id + "/versions", unique("again", "txt"), first).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_DUPLICATE"));
        ResultActions second = upload(owner, DOCS + "/" + id + "/versions", unique("spec-v2", "txt"), words("second")).andExpect(status().isOk())
                .andExpect(jsonPath("$.currentVersion.versionNumber").value(2))
                .andExpect(jsonPath("$.currentVersion.processingStatus").value("QUEUED"))
                .andExpect(jsonPath("$.fileName").value(doc.get("fileName").asText()));
        assertThat(etagOf(read(second))).isNotEqualTo(etagOf(doc));
        processAll();
        JsonNode detail = detail(owner, id);
        assertThat(detail.get("document").get("currentVersion").get("versionNumber").asInt()).isEqualTo(2);
        assertThat(detail.get("document").get("currentVersion").get("processingStatus").asText()).isEqualTo("READY");
        assertThat(detail.get("versions")).hasSize(2);
        assertThat(detail.get("ingestionHistory")).hasSize(2);
        assertThat(adminRows("SELECT string_agg(DISTINCT processing_status, ',') FROM knowledge.document_versions WHERE document_id = '" + id + "'")).containsExactly("READY");

        postAs(owner, DOCS + "/" + id + "/archive", etagOf(detail.get("document"))).andExpect(status().isOk());
        upload(owner, DOCS + "/" + id + "/versions", unique("late", "txt"), words("late")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOCUMENT_ARCHIVED"));
        postAs(owner, DOCS + "/" + id + "/retry", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_ARCHIVED"));
    }

    @Test
    @DisplayName("archive and restore: need If-Match, are refused when stale or repeated, keep the data, and the list filters by status and search")
    void archiveAndRestore() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Archive");
        String keep = unique("keep-me", "txt");
        JsonNode doc = uploaded(owner, kb, unique("archive-me", "txt"), words("archive"));
        uploaded(owner, kb, keep, words("keep"));
        String id = doc.get("documentId").asText();
        String path = DOCS + "/" + id;

        postAs(owner, path + "/archive", null).andExpect(status().isPreconditionRequired()).andExpect(jsonPath("$.code").value("IF_MATCH_REQUIRED"));
        postAs(owner, path + "/archive", "garbage").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_IF_MATCH"));
        postAs(owner, path + "/archive", "\"99\"").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_VERSION_CONFLICT"));
        postAs(owner, path + "/restore", etagOf(doc)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_NOT_ARCHIVED"));

        JsonNode archived = read(postAs(owner, path + "/archive", etagOf(doc)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ARCHIVED"))
                .andExpect(jsonPath("$.archivedAt").exists()));
        postAs(owner, path + "/archive", etagOf(archived)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_ALREADY_ARCHIVED"));

        String list = KB_BASE + "/" + kb + "/documents";
        assertThat(mvc.perform(get(list).header("Authorization", "Bearer " + owner)).andReturn().getResponse().getContentAsString()).contains(keep).doesNotContain(doc.get("fileName").asText());
        assertThat(read(mvc.perform(get(list).param("status", "ARCHIVED").header("Authorization", "Bearer " + owner))).get("totalElements").asInt()).isEqualTo(1);
        assertThat(read(mvc.perform(get(list).param("status", "ALL").header("Authorization", "Bearer " + owner))).get("totalElements").asInt()).isEqualTo(2);
        assertThat(read(mvc.perform(get(list).param("status", "ALL").param("q", "KEEP-ME").header("Authorization", "Bearer " + owner))).get("totalElements").asInt()).isEqualTo(1);
        assertThat(read(mvc.perform(get(list).param("status", "ALL").param("q", "100%").header("Authorization", "Bearer " + owner))).get("totalElements").asInt()).isZero();
        assertThat(read(mvc.perform(get(list).param("status", "ALL").param("size", "1").header("Authorization", "Bearer " + owner))).get("totalPages").asInt()).isEqualTo(2);
        mvc.perform(get(list).param("status", "DELETED").header("Authorization", "Bearer " + owner)).andExpect(status().isBadRequest());
        mvc.perform(get(list).param("size", "101").header("Authorization", "Bearer " + owner)).andExpect(status().isBadRequest());

        postAs(owner, path + "/restore", etagOf(archived)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        assertThat(adminRows("SELECT action FROM governance.audit_logs WHERE resource_id = '" + id + "' ORDER BY created_at, audit_id"))
                .containsExactly("DOCUMENT_UPLOADED", "DOCUMENT_ARCHIVED", "DOCUMENT_RESTORED");
    }

    @Test
    @DisplayName("archived knowledge base: uploads are refused with KB_ARCHIVED, reading still works")
    void archivedKnowledgeBase() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Soon archived");
        uploaded(owner, kb, unique("before", "txt"), words("before"));
        mvc.perform(post(KB_BASE + "/" + kb + "/archive").header("Authorization", "Bearer " + owner).header("If-Match", "\"0\"")).andExpect(status().isOk());
        upload(owner, KB_BASE + "/" + kb + "/documents", unique("after", "txt"), words("after")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KB_ARCHIVED"));
        getAs(owner, KB_BASE + "/" + kb + "/documents").andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));
    }

    // ---- failures and retry --------------------------------------------------------------------------------------------

    @Test
    @DisplayName("failures: a PDF without text fails with NO_TEXT_EXTRACTED, a damaged DOCX with EXTRACTION_FAILED; retry queues a new job; a READY document cannot be retried")
    void failuresAndRetry() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Failures");

        JsonNode scanned = uploaded(owner, kb, unique("scan", "pdf"), pdf(""));
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        try (var z = new java.util.zip.ZipOutputStream(zip)) {
            z.putNextEntry(new java.util.zip.ZipEntry("[Content_Types].xml"));
            z.write(text("<broken"));
            z.closeEntry();
        }
        JsonNode damaged = uploaded(owner, kb, unique("damaged", "docx"), zip.toByteArray());
        JsonNode good = uploaded(owner, kb, unique("good", "txt"), words("good"));
        processAll();

        JsonNode s = detail(owner, scanned.get("documentId").asText());
        assertThat(s.get("document").get("currentVersion").get("processingStatus").asText()).isEqualTo("FAILED");
        assertThat(s.get("document").get("currentVersion").get("errorCode").asText()).isEqualTo("NO_TEXT_EXTRACTED");
        assertThat(s.get("ingestionHistory").get(0).get("attemptCount").asInt()).isEqualTo(1);
        JsonNode d = detail(owner, damaged.get("documentId").asText());
        assertThat(d.get("document").get("currentVersion").get("errorCode").asText()).isEqualTo("EXTRACTION_FAILED");
        assertThat(adminRows("SELECT count(*) FROM governance.audit_logs WHERE action = 'INGESTION_FAILED' AND resource_id = '" + scanned.get("documentId").asText() + "'")).containsExactly("1");

        String scannedId = scanned.get("documentId").asText();
        postAs(owner, DOCS + "/" + good.get("documentId").asText() + "/retry", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_NOT_RETRYABLE"));
        postAs(owner, DOCS + "/" + scannedId + "/retry", null).andExpect(status().isOk()).andExpect(jsonPath("$.currentVersion.processingStatus").value("QUEUED"));
        postAs(owner, DOCS + "/" + scannedId + "/retry", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_NOT_RETRYABLE"));
        processAll();
        JsonNode again = detail(owner, scannedId);
        assertThat(again.get("ingestionHistory")).hasSize(2);
        assertThat(again.get("document").get("currentVersion").get("errorCode").asText()).isEqualTo("NO_TEXT_EXTRACTED");
        assertThat(adminRows("SELECT count(*) FROM governance.audit_logs WHERE action = 'DOCUMENT_RETRIED' AND resource_id = '" + scannedId + "'")).containsExactly("1");
    }

    @Test
    @DisplayName("transient storage problem: the job is retried with a delay and then succeeds; after the attempt limit it fails with STORAGE_READ_FAILED and can be retried by hand")
    void transientFailures() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "Transient");

        JsonNode flaky = uploaded(owner, kb, unique("flaky", "txt"), words("flaky"));
        String flakyId = flaky.get("documentId").asText();
        storage.failOpens.set(1);
        assertThat(processor.runOnce()).isTrue();
        assertThat(adminRows("SELECT j.status || '|' || v.processing_status || '|' || j.attempt_count FROM knowledge.ingestion_jobs j "
                + "JOIN knowledge.document_versions v ON v.version_id = j.version_id WHERE j.document_id = '" + flakyId + "'"))
                .containsExactly("QUEUED|QUEUED|1");
        assertThat(adminRows("SELECT a.outcome || '|' || a.error_code FROM knowledge.ingestion_attempts a JOIN knowledge.ingestion_jobs j ON j.job_id = a.job_id WHERE j.document_id = '" + flakyId + "'"))
                .containsExactly("FAILED|STORAGE_READ_FAILED");
        assertThat(processor.runOnce()).as("not due yet: the retry is delayed").isFalse();
        admin("UPDATE knowledge.ingestion_jobs SET next_attempt_at = now() WHERE document_id = '" + flakyId + "'");
        assertThat(processor.runOnce()).isTrue();
        JsonNode ok = detail(owner, flakyId);
        assertThat(ok.get("document").get("currentVersion").get("processingStatus").asText()).isEqualTo("READY");
        assertThat(ok.get("ingestionHistory").get(0).get("attemptCount").asInt()).isEqualTo(2);

        JsonNode broken = uploaded(owner, kb, unique("broken", "txt"), words("broken"));
        String brokenId = broken.get("documentId").asText();
        storage.failOpens.set(100);
        for (int attempt = 1; attempt <= 3; attempt++) {
            admin("UPDATE knowledge.ingestion_jobs SET next_attempt_at = now() WHERE document_id = '" + brokenId + "' AND status = 'QUEUED'");
            assertThat(processor.runOnce()).as("attempt " + attempt).isTrue();
        }
        storage.failOpens.set(0);
        JsonNode failed = detail(owner, brokenId);
        assertThat(failed.get("document").get("currentVersion").get("processingStatus").asText()).isEqualTo("FAILED");
        assertThat(failed.get("document").get("currentVersion").get("errorCode").asText()).isEqualTo("STORAGE_READ_FAILED");
        assertThat(failed.get("ingestionHistory").get(0).get("status").asText()).isEqualTo("FAILED");
        assertThat(failed.get("ingestionHistory").get(0).get("attemptCount").asInt()).isEqualTo(3);

        postAs(owner, DOCS + "/" + brokenId + "/retry", null).andExpect(status().isOk());
        processAll();
        assertThat(detail(owner, brokenId).get("document").get("currentVersion").get("processingStatus").asText()).isEqualTo("READY");
    }

    // ---- isolation -----------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("tenant isolation: another tenant's knowledge bases and documents are 404 for every operation, whatever ids or request values are guessed")
    void tenantIsolation() throws Exception {
        Org a = org();
        Org b = org();
        String ownerA = tok(a.owner());
        String ownerB = tok(b.owner());
        String kbA = createKb(ownerA, "Isolation A");
        JsonNode docA = uploaded(ownerA, kbA, unique("secret", "txt"), words("secret"));
        String idA = docA.get("documentId").asText();
        processAll();

        getAs(ownerB, KB_BASE + "/" + kbA + "/documents").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("KB_NOT_FOUND"));
        upload(ownerB, KB_BASE + "/" + kbA + "/documents", unique("x", "txt"), words("x")).andExpect(status().isNotFound());
        getAs(ownerB, DOCS + "/" + idA).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENT_NOT_FOUND"));
        upload(ownerB, DOCS + "/" + idA + "/versions", unique("x", "txt"), words("x")).andExpect(status().isNotFound());
        postAs(ownerB, DOCS + "/" + idA + "/retry", null).andExpect(status().isNotFound());
        postAs(ownerB, DOCS + "/" + idA + "/archive", etagOf(docA)).andExpect(status().isNotFound());
        postAs(ownerB, DOCS + "/" + idA + "/restore", etagOf(docA)).andExpect(status().isNotFound());
        // a tenant id in the request is not read at all
        mvc.perform(get(KB_BASE + "/" + kbA + "/documents").param("tenantId", a.tenant().toString()).header("X-Tenant-Id", a.tenant().toString())
                .header("Authorization", "Bearer " + ownerB)).andExpect(status().isNotFound());

        assertThat(detail(ownerA, idA).get("document").get("version").asLong()).isEqualTo(docA.get("version").asLong());
        assertThat(adminRows("SELECT count(*) FROM knowledge.documents WHERE tenant_id = '" + b.tenant() + "'")).containsExactly("0");
    }

    @Test
    @DisplayName("tenant state: reading stays possible only while the tenant is not closed, and changes need an active tenant")
    void tenantState() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "State");
        uploaded(owner, kb, unique("before", "txt"), words("before"));
        admin("UPDATE platform.tenants SET status = 'SUSPENDED' WHERE tenant_id = '" + org.tenant() + "'");
        upload(owner, KB_BASE + "/" + kb + "/documents", unique("while", "txt"), words("while")).andExpect(status().is4xxClientError());
        admin("UPDATE platform.tenants SET status = 'CLOSED' WHERE tenant_id = '" + org.tenant() + "'");
        getAs(owner, KB_BASE + "/" + kb + "/documents").andExpect(status().is4xxClientError());
        assertThat(adminRows("SELECT count(*) FROM knowledge.documents WHERE tenant_id = '" + org.tenant() + "'")).containsExactly("1");
    }
}
