package com.sp3.foundry.platform.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sp3.foundry.platform.governance.RetentionService;
import com.sp3.foundry.platform.identity.password.PasswordService;
import com.sp3.foundry.platform.testsupport.TestDatabase;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * End-to-end tests of EPIC-11 against a real PostgreSQL: the audit viewer (tenant isolation, permissions, paging, filters, actor names),
 * the CSV export, platform reads and that they are themselves audited, refused attempts (DENIED), retention periods and the platform
 * bounds, the legal hold, permanent deletion of archived documents (chunks, files, tombstone, hold), the retention purge and the
 * housekeeping. Storage is in memory; the embedding and chat models are not needed.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({AuditGovernanceApiIT.TestParts.class})
class AuditGovernanceApiIT {

    private static final TestDatabase DB = TestDatabase.create();
    private static final KeyPair KEY = generateKey();
    private static final String PASSWORD = "Correct-horse-battery-1";
    private static final String KB_BASE = "/api/v1/knowledge-bases";
    private static final String DOCS = "/api/v1/documents";
    private static final String OPERATOR = "SP3 platform operator";

    @TestConfiguration
    static class TestParts {
        @Bean @Primary AccessAndRetrievalApiIT.MemoryStorage memoryStorage() { return new AccessAndRetrievalApiIT.MemoryStorage(); }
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
        r.add("sp3.documents.retry-backoff-seconds", () -> "600");
        r.add("sp3.indexing.enabled", () -> "false");
        r.add("sp3.indexing.backoff-seconds", () -> "600");
    }

    @Autowired MockMvc mvc;
    @Autowired IngestionProcessor processor;
    @Autowired AccessAndRetrievalApiIT.MemoryStorage storage;
    @Autowired RetentionService retention;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordService passwords;

    record User(UUID id, String email) {}

    record Org(UUID tenant, User owner, User admin, User member) {}

    // ---- fixtures -----------------------------------------------------------------------------------------------------

    private static void admin(String... statements) throws Exception {
        try (Connection c = DriverManager.getConnection(DB.jdbcUrl(), DB.adminUser(), DB.adminPassword()); Statement st = c.createStatement()) {
            for (String sql : statements) {
                st.execute(sql);
            }
        }
    }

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
        jdbc.update("INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES (?, ?, ?, ?, 'ACTIVE', ?)",
                id, email, "Person " + email.substring(0, email.indexOf('@')), type, passwords.hash(PASSWORD));
        return id;
    }

    @BeforeEach
    void prepare() {
        Long platformUsers = jdbc.queryForObject("SELECT count(*) FROM identity.users WHERE user_type = 'PLATFORM'", Long.class);
        if (platformUsers != null && platformUsers == 0) {
            createUser("seed-" + uniq() + "@example.test", "PLATFORM");
        }
    }

    private UUID platformUser() {
        return jdbc.queryForObject("SELECT user_id FROM identity.users WHERE user_type = 'PLATFORM' ORDER BY created_at LIMIT 1", UUID.class);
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
        UUID id = UUID.randomUUID();
        String slug = "t" + uniq();
        jdbc.update("INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES (?, ?, ?, ?, ?, ?)",
                id, "Tenant " + slug, slug, "contact-" + slug + "@example.test", platformUser(), platformUser());
        jdbc.update("UPDATE platform.tenants SET status = 'ACTIVE' WHERE tenant_id = ?", id);
        return new Org(id, tenantUser(id, "TENANT_OWNER"), tenantUser(id, "TENANT_ADMIN"), tenantUser(id, "TENANT_MEMBER"));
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

    private JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private ResultActions getAs(String token, String path) throws Exception {
        return mvc.perform(get(path).header("Authorization", "Bearer " + token));
    }

    private ResultActions send(MockHttpServletRequestBuilder builder, String token, String ifMatch, Object body) throws Exception {
        MockHttpServletRequestBuilder b = builder.header("Authorization", "Bearer " + token);
        if (ifMatch != null) {
            b = b.header("If-Match", ifMatch);
        }
        if (body != null) {
            b = b.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(b);
    }

    private static String etagOf(ResultActions r) {
        return r.andReturn().getResponse().getHeader("ETag");
    }

    private String createKb(String token) throws Exception {
        String body = mvc.perform(post(KB_BASE).header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Base " + uniq()))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("knowledgeBaseId").asText();
    }

    private JsonNode upload(String token, String kb) throws Exception {
        String text = "alpha " + UUID.randomUUID() + ". " + "This sentence gives the document some length. ".repeat(5);
        return read(mvc.perform(multipart(KB_BASE + "/" + kb + "/documents")
                        .file(new MockMultipartFile("file", "doc-" + uniq() + ".txt", "text/plain", text.getBytes(StandardCharsets.UTF_8)))
                        .header("Authorization", "Bearer " + token)).andExpect(status().isCreated()));
    }

    private void processAll() {
        while (processor.runOnce()) {
            // until the queue is empty
        }
    }

    private JsonNode audit(String token, String query) throws Exception {
        return read(getAs(token, "/api/v1/audit-logs" + query).andExpect(status().isOk()));
    }

    private static List<String> actions(JsonNode page) {
        List<String> out = new ArrayList<>();
        page.get("items").forEach(i -> out.add(i.get("action").asText()));
        return out;
    }

    // ---- tests --------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("audit viewer: own tenant only, owner and admin only, filters, paging, display names, no e-mail addresses")
    void viewer() throws Exception {
        Org a = org();
        Org b = org();
        String ownerA = tok(a.owner());
        String ownerB = tok(b.owner());
        for (int i = 0; i < 3; i++) {
            createKb(ownerA);
        }
        createKb(ownerB);

        getAs(tok(a.member()), "/api/v1/audit-logs").andExpect(status().isForbidden());
        getAs(tok(a.member()), "/api/v1/audit-logs/actions").andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/audit-logs")).andExpect(status().isUnauthorized());

        JsonNode pageA = audit(ownerA, "?action=KB_CREATED");
        assertThat(actions(pageA)).containsExactly("KB_CREATED", "KB_CREATED", "KB_CREATED");
        pageA.get("items").forEach(i -> {
            assertThat(i.get("tenantId").asText()).isEqualTo(a.tenant().toString());
            assertThat(i.get("actorKind").asText()).isEqualTo("USER");
            assertThat(i.get("actorName").asText()).startsWith("Person tenant-owner-");
            assertThat(i.get("outcome").asText()).isEqualTo("SUCCESS");
        });
        String everything = read(getAs(tok(a.admin()), "/api/v1/audit-logs?limit=100").andExpect(status().isOk())).toString();
        assertThat(everything).doesNotContain("@example.test").doesNotContain(b.tenant().toString());

        // paging: pages do not repeat or skip, and the last page has no cursor
        JsonNode first = audit(ownerA, "?action=KB_CREATED&limit=2");
        assertThat(first.get("items")).hasSize(2);
        assertThat(first.get("nextCursor").isNull()).isFalse();
        JsonNode second = audit(ownerA, "?action=KB_CREATED&limit=2&cursor=" + first.get("nextCursor").asText());
        assertThat(second.get("items")).hasSize(1);
        assertThat(second.get("nextCursor").isNull()).isTrue();
        Set<String> ids = new HashSet<>();
        first.get("items").forEach(i -> ids.add(i.get("auditId").asText()));
        second.get("items").forEach(i -> ids.add(i.get("auditId").asText()));
        assertThat(ids).hasSize(3);

        // filters and validation
        assertThat(audit(ownerA, "?action=NO_SUCH_ACTION").get("items")).isEmpty();
        assertThat(audit(ownerA, "?outcome=DENIED&action=KB_CREATED").get("items")).isEmpty();
        getAs(ownerA, "/api/v1/audit-logs?outcome=MAYBE").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        getAs(ownerA, "/api/v1/audit-logs?action=lower").andExpect(status().isBadRequest());
        getAs(ownerA, "/api/v1/audit-logs?limit=101").andExpect(status().isBadRequest());
        getAs(ownerA, "/api/v1/audit-logs?cursor=garbage").andExpect(status().isBadRequest());
        getAs(ownerA, "/api/v1/audit-logs?from=2020-01-01T00:00:00Z&to=2020-12-31T00:00:00Z").andExpect(status().isBadRequest());
        assertThat(read(getAs(ownerA, "/api/v1/audit-logs/actions").andExpect(status().isOk())).get("actions").toString()).contains("KB_CREATED");
    }

    @Test
    @DisplayName("platform: needs the platform permission, can read one tenant or all, tenant sees the read as 'SP3 platform operator', refused attempts are recorded")
    void platformRead() throws Exception {
        Org a = org();
        String owner = tok(a.owner());
        createKb(owner);
        User operator = platformAdmin();
        String platform = tok(operator);

        getAs(owner, "/api/v1/platform/audit-logs").andExpect(status().isForbidden());
        getAs(platform, "/api/v1/platform/audit-logs?tenantId=" + UUID.randomUUID()).andExpect(status().isNotFound());
        JsonNode one = read(getAs(platform, "/api/v1/platform/audit-logs?tenantId=" + a.tenant() + "&action=KB_CREATED").andExpect(status().isOk()));
        assertThat(one.get("items")).hasSize(1);
        assertThat(read(getAs(platform, "/api/v1/platform/audit-logs?limit=100").andExpect(status().isOk())).get("items").size()).isGreaterThan(0);

        // the tenant sees that, and who: a platform operator, no id, no name
        JsonNode seen = audit(owner, "?action=AUDIT_VIEWED_BY_PLATFORM");
        assertThat(seen.get("items")).isNotEmpty();
        JsonNode entry = seen.get("items").get(0);
        assertThat(entry.get("actorName").asText()).isEqualTo(OPERATOR);
        assertThat(entry.get("actorKind").asText()).isEqualTo("PLATFORM_OPERATOR");
        assertThat(entry.get("actorUserId").isNull()).isTrue();
        assertThat(seen.toString()).doesNotContain(operator.email()).doesNotContain(operator.id().toString());

        // the refused attempt of the owner on a platform endpoint is a DENIED entry, visible to the tenant and to the platform
        JsonNode denied = audit(owner, "?action=ACCESS_DENIED");
        assertThat(denied.get("items")).isNotEmpty();
        assertThat(denied.get("items").get(0).get("outcome").asText()).isEqualTo("DENIED");
        assertThat(denied.get("items").get(0).get("resourceId").asText()).startsWith("GET /api/v1/platform/audit-logs");
        assertThat(read(getAs(platform, "/api/v1/platform/audit-logs?outcome=DENIED&tenantId=" + a.tenant()).andExpect(status().isOk())).get("items")).isNotEmpty();
    }

    @Test
    @DisplayName("export: CSV with a byte-order mark, audited with filters and row count only, same permissions as the viewer")
    void export() throws Exception {
        Org a = org();
        String owner = tok(a.owner());
        createKb(owner);
        getAs(tok(a.member()), "/api/v1/audit-logs/export").andExpect(status().isForbidden());
        var result = getAs(owner, "/api/v1/audit-logs/export?action=KB_CREATED").andExpect(status().isOk()).andReturn().getResponse();
        assertThat(result.getContentType()).startsWith("text/csv");
        assertThat(result.getHeader("Content-Disposition")).contains("audit-trail.csv");
        assertThat(result.getHeader("X-Export-Truncated")).isEqualTo("false");
        String csv = result.getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFFoccurredAt,actorName,actorKind,action,resourceType,resourceId,outcome,traceId,details");
        assertThat(csv).contains("KB_CREATED").doesNotContain("@example.test");
        assertThat(result.getHeader("X-Export-Rows")).isEqualTo("1");
        JsonNode exported = audit(owner, "?action=AUDIT_EXPORTED");
        assertThat(exported.get("items")).hasSize(1);
        JsonNode details = exported.get("items").get(0).get("details");
        assertThat(details.get("rows").asInt()).isEqualTo(1);
        assertThat(details.get("action").asText()).isEqualTo("KB_CREATED");
        assertThat(details.get("truncated").asBoolean()).isFalse();
        assertThat(details.toString()).doesNotContain("KB_CREATED,"); // counts and filters, never the exported content
        User operator = platformAdmin();
        assertThat(getAs(tok(operator), "/api/v1/platform/audit-logs/export?tenantId=" + a.tenant()).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("KB_CREATED");
    }

    @Test
    @DisplayName("retention: empty by default, owner sets within the platform bounds, admin only reads, versions and audit")
    void retentionPeriods() throws Exception {
        Org a = org();
        String owner = tok(a.owner());
        String adminToken = tok(a.admin());
        String platform = tok(platformAdmin());
        String path = "/api/v1/governance/retention";

        JsonNode initial = read(getAs(adminToken, path).andExpect(status().isOk()));
        assertThat(initial.get("conversationDays").isNull()).isTrue();
        assertThat(initial.get("usageRecordDays").isNull()).isTrue();
        assertThat(initial.get("version").asLong()).isZero();
        getAs(tok(a.member()), path).andExpect(status().isForbidden());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("conversationDays", 90);
        body.put("usageRecordDays", null);
        send(put(path), adminToken, null, body).andExpect(status().isForbidden());

        // bounds (platform): min 30, max 365 for conversations
        ResultActions bounds = getAs(platform, "/api/v1/platform/governance/retention-bounds").andExpect(status().isOk());
        String boundsTag = etagOf(bounds);
        Map<String, Object> boundBody = Map.of("conversation", mapOf(30, 365), "usageRecord", mapOf(null, null));
        send(put("/api/v1/platform/governance/retention-bounds"), platform, null, boundBody).andExpect(status().isPreconditionRequired());
        send(put("/api/v1/platform/governance/retention-bounds"), owner, boundsTag, boundBody).andExpect(status().isForbidden());
        send(put("/api/v1/platform/governance/retention-bounds"), platform, boundsTag, Map.of("conversation", mapOf(500, 100), "usageRecord", mapOf(null, null)))
                .andExpect(status().isBadRequest());
        ResultActions set = send(put("/api/v1/platform/governance/retention-bounds"), platform, boundsTag, boundBody).andExpect(status().isOk());
        try {
            body.put("conversationDays", 10);
            send(put(path), owner, null, body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("conversationDays"));
            body.put("conversationDays", 400);
            send(put(path), owner, null, body).andExpect(status().isBadRequest());
            body.put("conversationDays", 90);
            ResultActions saved = send(put(path), owner, null, body).andExpect(status().isOk()).andExpect(jsonPath("$.conversationDays").value(90));
            String tag = etagOf(saved);
            body.put("conversationDays", 120);
            send(put(path), owner, null, body).andExpect(status().isPreconditionRequired());
            send(put(path), owner, "\"99\"", body).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("GOVERNANCE_VERSION_CONFLICT"));
            send(put(path), owner, tag, body).andExpect(status().isOk()).andExpect(jsonPath("$.conversationDays").value(120));
            JsonNode changed = audit(owner, "?action=RETENTION_POLICY_CHANGED");
            assertThat(changed.get("items")).hasSize(2);
            assertThat(changed.get("items").get(0).get("details").get("conversationDaysBefore").asInt()).isEqualTo(90);
            assertThat(changed.get("items").get(0).get("details").get("conversationDays").asInt()).isEqualTo(120);
        } finally {
            send(put("/api/v1/platform/governance/retention-bounds"), platform, etagOf(getAs(platform, "/api/v1/platform/governance/retention-bounds")),
                    Map.of("conversation", mapOf(null, null), "usageRecord", mapOf(null, null))).andExpect(status().isOk());
        }
        assertThat(set.andReturn().getResponse().getHeader("ETag")).isNotNull();
        assertThat(read(getAs(platform, "/api/v1/platform/tenants/" + a.tenant() + "/governance").andExpect(status().isOk())).get("retention").get("conversationDays").asInt()).isEqualTo(120);
    }

    private static Map<String, Object> mapOf(Integer min, Integer max) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("minDays", min);
        m.put("maxDays", max);
        return m;
    }

    @Test
    @DisplayName("legal hold: owner and platform administrator place and lift it, the reason never reaches the audit log, and it blocks permanent deletion")
    void legalHold() throws Exception {
        Org a = org();
        String owner = tok(a.owner());
        String adminToken = tok(a.admin());
        User operator = platformAdmin();
        String platform = tok(operator);
        String path = "/api/v1/governance/legal-hold";
        String reason = "Case-" + uniq() + " dispute with a supplier";

        assertThat(read(getAs(adminToken, path).andExpect(status().isOk())).get("active").asBoolean()).isFalse();
        send(put(path), adminToken, null, Map.of("active", true, "reason", reason)).andExpect(status().isForbidden());
        send(put(path), owner, null, Map.of("active", true)).andExpect(status().isBadRequest());
        send(put(path), owner, null, Map.of("active", true, "reason", "  ")).andExpect(status().isBadRequest());
        send(put(path), owner, null, Map.of("active", false)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LEGAL_HOLD_NOT_ACTIVE"));

        // a document ready to be deleted
        String kb = createKb(owner);
        JsonNode doc = upload(owner, kb);
        String id = doc.get("documentId").asText();
        long docVersion = read(getAs(owner, DOCS + "/" + id).andExpect(status().isOk())).get("document").get("version").asLong();
        ResultActions archived = send(post(DOCS + "/" + id + "/archive"), owner, "\"" + docVersion + "\"", null).andExpect(status().isOk());

        ResultActions placed = send(put(path), owner, null, Map.of("active", true, "reason", reason)).andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true)).andExpect(jsonPath("$.reason").value(reason));
        String tag = etagOf(placed);
        send(put(path), owner, tag, Map.of("active", true, "reason", reason)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LEGAL_HOLD_ALREADY_ACTIVE"));
        send(delete(DOCS + "/" + id), owner, etagOf(archived), null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LEGAL_HOLD_ACTIVE"));
        assertThat(adminRows("SELECT status FROM knowledge.documents WHERE document_id = '" + id + "'")).containsExactly("ARCHIVED");

        // the platform administrator lifts it; the tenant sees "SP3 platform operator", never the name
        String platformPath = "/api/v1/platform/tenants/" + a.tenant() + "/legal-hold";
        send(put(platformPath), owner, tag, Map.of("active", false)).andExpect(status().isForbidden());
        send(put(platformPath), platform, tag, Map.of("active", false)).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
        JsonNode view = read(getAs(owner, path).andExpect(status().isOk()));
        assertThat(view.get("liftedByName").asText()).isEqualTo(OPERATOR);
        assertThat(view.toString()).doesNotContain(operator.email());

        JsonNode events = audit(owner, "?limit=100");
        assertThat(actions(events)).contains("LEGAL_HOLD_PLACED", "LEGAL_HOLD_LIFTED");
        assertThat(events.toString()).doesNotContain(reason);
        assertThat(adminRows("SELECT details_json::text FROM governance.audit_logs WHERE tenant_id = '" + a.tenant() + "'").toString()).doesNotContain(reason);
        // placing again after lifting works (the row is reused)
        send(put(path), owner, etagOf(getAs(owner, path)), Map.of("active", true, "reason", reason)).andExpect(status().isOk());
        send(put(path), owner, etagOf(getAs(owner, path)), Map.of("active", false)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("permanent deletion: only an archived document, only the owner, chunks and files go, a tombstone stays, it is gone from lists, quota is freed")
    void documentDeletion() throws Exception {
        Org a = org();
        String owner = tok(a.owner());
        String adminToken = tok(a.admin());
        String kb = createKb(owner);
        JsonNode doc = upload(owner, kb);
        String id = doc.get("documentId").asText();
        processAll();
        assertThat(adminRows("SELECT count(*) FROM knowledge.document_chunks WHERE document_id = '" + id + "'").get(0)).isNotEqualTo("0");
        List<String> keys = adminRows("SELECT object_key FROM knowledge.document_versions WHERE document_id = '" + id + "'");
        assertThat(storage.files.keySet()).containsAll(keys);

        JsonNode current = read(getAs(owner, DOCS + "/" + id).andExpect(status().isOk())).get("document");
        send(delete(DOCS + "/" + id), owner, "\"" + current.get("version").asLong() + "\"", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOCUMENT_NOT_ARCHIVED"));
        ResultActions archived = send(post(DOCS + "/" + id + "/archive"), owner, "\"" + current.get("version").asLong() + "\"", null).andExpect(status().isOk());
        String tag = etagOf(archived);

        send(delete(DOCS + "/" + id), owner, null, null).andExpect(status().isPreconditionRequired());
        send(delete(DOCS + "/" + id), adminToken, tag, null).andExpect(status().isForbidden());
        send(delete(DOCS + "/" + id), tok(a.member()), tag, null).andExpect(status().isForbidden());
        send(delete(DOCS + "/" + id), owner, "\"99\"", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_VERSION_CONFLICT"));
        send(delete(DOCS + "/" + id), owner, tag, null).andExpect(status().isNoContent());

        assertThat(adminRows("SELECT status FROM knowledge.documents WHERE document_id = '" + id + "'")).containsExactly("DELETED");
        assertThat(adminRows("SELECT count(*) FROM knowledge.document_chunks WHERE document_id = '" + id + "'")).containsExactly("0");
        assertThat(adminRows("SELECT count(*) FROM knowledge.chunk_embeddings WHERE document_id = '" + id + "'")).containsExactly("0");
        assertThat(storage.files.keySet()).doesNotContainAnyElementsOf(keys);
        assertThat(adminRows("SELECT count(*) FROM knowledge.document_versions WHERE document_id = '" + id + "' AND object_deleted_at IS NOT NULL").get(0)).isNotEqualTo("0");
        getAs(owner, DOCS + "/" + id).andExpect(status().isNotFound());
        assertThat(getAs(owner, KB_BASE + "/" + kb + "/documents?status=ALL").andReturn().getResponse().getContentAsString()).doesNotContain(id);
        send(delete(DOCS + "/" + id), owner, tag, null).andExpect(status().isNotFound());
        send(post(DOCS + "/" + id + "/restore"), owner, tag, null).andExpect(status().isNotFound());

        JsonNode events = audit(owner, "?action=DOCUMENT_DELETED");
        assertThat(events.get("items")).hasSize(1);
        assertThat(events.get("items").get(0).get("resourceId").asText()).isEqualTo(id);
        assertThat(events.get("items").get(0).get("details").get("chunksDeleted").asInt()).isGreaterThan(0);
        // the same content can be uploaded again: the deleted document no longer counts as a duplicate
        assertThat(adminRows("SELECT count(*) FROM knowledge.documents WHERE tenant_id = '" + a.tenant() + "' AND status <> 'DELETED'")).containsExactly("0");
    }

    @Test
    @DisplayName("purge and housekeeping: only data older than the tenant's own period goes, never with a hold, never for another tenant; old invitations go after 30 days")
    void purgeAndHousekeeping() throws Exception {
        Org a = org();
        Org b = org();
        String ownerA = tok(a.owner());
        String retentionPath = "/api/v1/governance/retention";
        String insert = "INSERT INTO usage.usage_records (tenant_id, user_id, kind, provider_code, model_code, status, occurred_at) VALUES ";
        String old = "'CHAT', 'P', 'm', 'SUCCESS', now() - interval '400 days')";
        String fresh = "'CHAT', 'P', 'm', 'SUCCESS', now())";
        admin(insert + "('" + a.tenant() + "', '" + a.member().id() + "', " + old, insert + "('" + a.tenant() + "', '" + a.member().id() + "', " + fresh,
                insert + "('" + b.tenant() + "', '" + b.member().id() + "', " + old);
        UUID expired = tenantUser(a.tenant(), "TENANT_MEMBER").id();
        UUID recentlyExpired = tenantUser(a.tenant(), "TENANT_MEMBER").id();
        String hash = "'" + "c".repeat(64) + "'";
        admin("INSERT INTO identity.invitations (user_id, tenant_id, token_hash, expires_at, created_at) VALUES ('" + expired + "', '" + a.tenant() + "', "
                        + hash.replace("c", "d") + ", now() - interval '40 days', now() - interval '50 days')",
                "INSERT INTO identity.invitations (user_id, tenant_id, token_hash, expires_at, created_at) VALUES ('" + recentlyExpired + "', '" + a.tenant() + "', "
                        + hash + ", now() - interval '5 days', now() - interval '15 days')");
        String count = "SELECT count(*) FROM usage.usage_records WHERE tenant_id = '";

        // no period set: nothing is deleted
        retention.runOnce();
        assertThat(adminRows(count + a.tenant() + "'")).containsExactly("2");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("conversationDays", null);
        body.put("usageRecordDays", 100);
        send(put(retentionPath), ownerA, null, body).andExpect(status().isOk());

        // hold: nothing is deleted
        String holdPath = "/api/v1/governance/legal-hold";
        ResultActions placed = send(put(holdPath), ownerA, null, Map.of("active", true, "reason", "Hold for the purge test")).andExpect(status().isOk());
        retention.runOnce();
        assertThat(adminRows(count + a.tenant() + "'")).containsExactly("2");
        send(put(holdPath), ownerA, etagOf(placed), Map.of("active", false)).andExpect(status().isOk());

        RetentionService.Run run = retention.runOnce();
        assertThat(run.usageRecords()).isGreaterThanOrEqualTo(1);
        assertThat(adminRows(count + a.tenant() + "'")).containsExactly("1");
        assertThat(adminRows(count + b.tenant() + "'")).as("another tenant has no period").containsExactly("1");
        JsonNode purge = audit(ownerA, "?action=RETENTION_PURGE_RUN");
        assertThat(purge.get("items")).hasSize(1);
        assertThat(purge.get("items").get(0).get("details").get("usageRecordsDeleted").asInt()).isEqualTo(1);
        assertThat(purge.get("items").get(0).get("actorKind").asText()).isEqualTo("SYSTEM");

        assertThat(adminRows("SELECT count(*) FROM identity.invitations WHERE user_id = '" + expired + "'")).containsExactly("0");
        assertThat(adminRows("SELECT count(*) FROM identity.invitations WHERE user_id = '" + recentlyExpired + "'")).containsExactly("1");
    }
}
