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
import com.sp3.foundry.platform.aimodel.gateway.ChatRequest;
import com.sp3.foundry.platform.aimodel.gateway.ChatResult;
import com.sp3.foundry.platform.aimodel.gateway.EmbeddingRequest;
import com.sp3.foundry.platform.aimodel.gateway.EmbeddingResult;
import com.sp3.foundry.platform.aimodel.gateway.GatewayErrorCode;
import com.sp3.foundry.platform.aimodel.gateway.GatewayException;
import com.sp3.foundry.platform.aimodel.gateway.GatewayTarget;
import com.sp3.foundry.platform.aimodel.gateway.ModelGateway;
import com.sp3.foundry.platform.retrieval.RetrievalService;
import com.sp3.foundry.platform.identity.password.PasswordService;
import com.sp3.foundry.platform.retrieval.RetrievalDtos.SearchResponse;
import com.sp3.foundry.platform.testsupport.TestDatabase;
import java.io.ByteArrayInputStream;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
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
 * End-to-end tests of EPIC-07 against a real PostgreSQL with pgvector: departments, who may read a document (access lists),
 * the document list and detail that follow it, and permission-aware retrieval, with two tenants and the roles owner, admin,
 * member and reviewer.
 *
 * <p>The embedding provider is a TEST-ONLY fake gateway that returns one-hot vectors chosen by a word in the text ("alpha",
 * "beta"): it proves the platform's own wiring and filters, not retrieval quality or any real provider. Workers are switched
 * off; the tests call the processor and the indexer directly. Storage is in memory.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({AccessAndRetrievalApiIT.TestParts.class})
class AccessAndRetrievalApiIT {

    private static final TestDatabase DB = TestDatabase.create();
    private static final KeyPair KEY = generateKey();
    private static final String PASSWORD = "Correct-horse-battery-1";
    private static final String KB_BASE = "/api/v1/knowledge-bases";
    private static final String DOCS = "/api/v1/documents";
    private static final String DEPTS = "/api/v1/departments";
    private static final int DIMS = 1024;

    /** TEST-ONLY gateway: deterministic one-hot vectors; can be told to fail. */
    static final class FakeGateway implements ModelGateway {
        final AtomicReference<GatewayErrorCode> failWith = new AtomicReference<>();
        final List<String> questions = java.util.Collections.synchronizedList(new ArrayList<>());
        final List<EmbeddingRequest.InputType> inputTypes = java.util.Collections.synchronizedList(new ArrayList<>());

        @Override
        public ChatResult chat(GatewayTarget target, ChatRequest request) {
            throw new UnsupportedOperationException("not used by these tests");
        }

        @Override
        public EmbeddingResult embed(GatewayTarget target, EmbeddingRequest request) {
            GatewayErrorCode failure = failWith.get();
            if (failure != null) {
                throw new GatewayException(failure);
            }
            inputTypes.add(request.inputType());
            if (request.inputType() == EmbeddingRequest.InputType.QUERY) {
                questions.addAll(request.inputs());
            }
            List<float[]> vectors = new ArrayList<>();
            for (String text : request.inputs()) {
                float[] v = new float[DIMS];
                v[text.contains("alpha") ? 0 : text.contains("beta") ? 1 : 2] = 1f;
                vectors.add(v);
            }
            return new EmbeddingResult(vectors, request.inputs().size() * 10L, target.settings().providerCode(), target.modelCode(), 1);
        }

        void reset() {
            failWith.set(null);
            questions.clear();
            inputTypes.clear();
        }
    }

    /** Keeps files in memory. */
    static final class MemoryStorage implements DocumentStorage {
        final Map<String, byte[]> files = new ConcurrentHashMap<>();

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
            byte[] bytes = files.get(key);
            if (bytes == null) {
                throw new IOException("missing object");
            }
            return new ByteArrayInputStream(bytes);
        }

        @Override public void delete(String key) { files.remove(key); }
    }

    @TestConfiguration
    static class TestParts {
        @Bean @Primary MemoryStorage memoryStorage() { return new MemoryStorage(); }

        @Bean @Primary FakeGateway fakeGateway() { return new FakeGateway(); }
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
    @Autowired DocumentIndexer indexer;
    @Autowired RetrievalService retrieval;
    @Autowired FakeGateway gateway;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordService passwords;

    record User(UUID id, String email) {}

    record Org(UUID tenant, User owner, User admin, User member1, User member2, User reviewer) {}

    record Model(UUID modelId, UUID configId) {}

    // ---- fixtures -----------------------------------------------------------------------------------------------------

    private static void admin(String... statements) throws Exception {
        try (Connection c = DriverManager.getConnection(DB.jdbcUrl(), DB.adminUser(), DB.adminPassword());
             Statement st = c.createStatement()) {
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
        jdbc.update("INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES (?, ?, 'Test', ?, 'ACTIVE', ?)",
                id, email, type, passwords.hash(PASSWORD));
        return id;
    }

    @BeforeEach
    void prepare() throws Exception {
        Long platformUsers = jdbc.queryForObject("SELECT count(*) FROM identity.users WHERE user_type = 'PLATFORM'", Long.class);
        if (platformUsers != null && platformUsers == 0) {
            createUser("seed-" + uniq() + "@example.test", "PLATFORM");
        }
        admin("UPDATE knowledge.ingestion_jobs SET status = 'CANCELLED', locked_by = NULL, lease_until = NULL, finished_at = now() "
                + "WHERE status IN ('QUEUED', 'RUNNING')");
        gateway.reset();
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
        return new Org(id, tenantUser(id, "TENANT_OWNER"), tenantUser(id, "TENANT_ADMIN"), tenantUser(id, "TENANT_MEMBER"),
                tenantUser(id, "TENANT_MEMBER"), tenantUser(id, "TENANT_REVIEWER"));
    }

    private UUID providerId() throws Exception {
        List<String> existing = adminRows("SELECT provider_id FROM ai_model.model_providers WHERE code = 'TESTEMB'");
        if (!existing.isEmpty()) {
            return UUID.fromString(existing.get(0));
        }
        UUID id = UUID.randomUUID();
        UUID actor = platformUser();
        admin("INSERT INTO ai_model.model_providers (provider_id, code, name, status, approved_by, approved_at, created_by, updated_by) VALUES ('"
                        + id + "', 'TESTEMB', 'Test embeddings', 'ACTIVE', '" + actor + "', now(), '" + actor + "', '" + actor + "')",
                "INSERT INTO ai_model.provider_secret_refs (provider_id, secret_resource_name, created_by, updated_by) VALUES ('"
                        + id + "', 'env:SP3_TEST_EMBED_KEY', '" + actor + "', '" + actor + "')");
        return id;
    }

    private Model embeddingModel(UUID tenant) throws Exception {
        UUID provider = providerId();
        UUID actor = platformUser();
        UUID modelId = UUID.randomUUID();
        UUID configId = UUID.randomUUID();
        String code = "embed-" + uniq();
        admin("INSERT INTO ai_model.model_catalog (model_id, provider_id, model_code, display_name, status, supports_chat, supports_embedding, "
                        + "embedding_dimensions, created_by, updated_by) VALUES ('" + modelId + "', '" + provider + "', '" + code + "', '" + code
                        + "', 'ACTIVE', false, true, " + DIMS + ", '" + actor + "', '" + actor + "')",
                "INSERT INTO ai_model.tenant_model_configs (config_id, tenant_id, model_id, purpose, created_by, updated_by) VALUES ('"
                        + configId + "', '" + tenant + "', '" + modelId + "', 'EMBEDDING', '" + actor + "', '" + actor + "')");
        return new Model(modelId, configId);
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

    private String createKb(String token, String name) throws Exception {
        String body = mvc.perform(post(KB_BASE).header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", name + " " + uniq()))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("knowledgeBaseId").asText();
    }

    private JsonNode upload(String token, String kb, String text) throws Exception {
        return read(mvc.perform(multipart(KB_BASE + "/" + kb + "/documents")
                        .file(new MockMultipartFile("file", "doc-" + uniq() + ".txt", "text/plain", text.getBytes(StandardCharsets.UTF_8)))
                        .header("Authorization", "Bearer " + token)).andExpect(status().isCreated()));
    }

    private String kbEtag(String token, String kb) throws Exception {
        return "\"" + read(getAs(token, KB_BASE + "/" + kb).andExpect(status().isOk())).get("version").asLong() + "\"";
    }

    private void chooseModel(String token, String kb, UUID modelId) throws Exception {
        send(put(KB_BASE + "/" + kb + "/embedding-model"), token, kbEtag(token, kb), Map.of("modelId", modelId)).andExpect(status().isOk());
    }

    private String docEtag(String token, String doc) throws Exception {
        return etagOf(getAs(token, DOCS + "/" + doc + "/access").andExpect(status().isOk()));
    }

    /** Replaces the access list of a document as a manager. */
    private ResultActions setAccess(String token, String doc, String mode, List<Map<String, Object>> principals) throws Exception {
        return send(put(DOCS + "/" + doc + "/access"), token, docEtag(token, doc), Map.of("mode", mode, "principals", principals));
    }

    private static Map<String, Object> user(User u) {
        return Map.of("type", "USER", "id", u.id().toString());
    }

    private static Map<String, Object> dept(String id) {
        return Map.of("type", "DEPARTMENT", "id", id);
    }

    private String createDept(String token, String name) throws Exception {
        return read(send(post(DEPTS), token, null, Map.of("name", name)).andExpect(status().isCreated())).get("department").get("departmentId").asText();
    }

    private String deptEtag(String token, String dept) throws Exception {
        return etagOf(getAs(token, DEPTS + "/" + dept).andExpect(status().isOk()));
    }

    private ResultActions setMembers(String token, String dept, User... members) throws Exception {
        return send(put(DEPTS + "/" + dept + "/members"), token, deptEtag(token, dept),
                Map.of("userIds", java.util.Arrays.stream(members).map(m -> m.id().toString()).toList()));
    }

    private Set<String> listedDocuments(String token, String kb) throws Exception {
        JsonNode page = read(getAs(token, KB_BASE + "/" + kb + "/documents?size=100").andExpect(status().isOk()));
        Set<String> ids = new java.util.HashSet<>();
        page.get("items").forEach(d -> ids.add(d.get("documentId").asText()));
        assertThat(page.get("totalElements").asLong()).as("total follows the filter").isEqualTo(ids.size());
        return ids;
    }

    private void processAll() {
        while (processor.runOnce()) {
            // until the queue is empty
        }
    }

    private void indexAll() {
        while (indexer.runOnce()) {
            // until nothing is due
        }
    }

    private static String alpha() {
        return "alpha " + UUID.randomUUID() + ". " + "This sentence gives the document some length. ".repeat(5);
    }

    private static Set<String> docIds(SearchResponse r) {
        return r.results().stream().map(c -> c.source().documentId().toString()).collect(Collectors.toSet());
    }

    private SearchResponse ask(User who, Org org, List<String> kbs, String question) {
        return retrieval.retrieve(who.id(), org.tenant(), kbs.stream().map(UUID::fromString).toList(), question, 20);
    }

    // ---- departments --------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("departments: create, duplicate name, rename with If-Match, members, permissions, tenant isolation, delete")
    void departmentsLifecycle() throws Exception {
        Org org = org();
        Org other = org();
        String owner = tok(org.owner());
        String admin = tok(org.admin());
        String member = tok(org.member1());

        ResultActions created = send(post(DEPTS), owner, null, Map.of("name", "  Finance ", "description", "Money people")).andExpect(status().isCreated());
        JsonNode body = read(created);
        String id = body.get("department").get("departmentId").asText();
        assertThat(body.get("department").get("name").asText()).isEqualTo("Finance");
        assertThat(body.get("department").get("memberCount").asLong()).isZero();
        assertThat(etagOf(created)).isEqualTo("\"" + body.get("department").get("version").asLong() + "\"");

        send(post(DEPTS), owner, null, Map.of("name", "FINANCE")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DEPARTMENT_NAME_CONFLICT"));
        send(post(DEPTS), owner, null, Map.of("name", "   ")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        createDept(owner, "Legal " + uniq());

        // rename: If-Match is required and checked
        send(put(DEPTS + "/" + id), owner, null, Map.of("name", "Finance and Tax")).andExpect(status().isPreconditionRequired());
        send(put(DEPTS + "/" + id), owner, "\"abc\"", Map.of("name", "x")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_IF_MATCH"));
        String etag = deptEtag(owner, id);
        send(put(DEPTS + "/" + id), owner, etag, Map.of("name", "Finance and Tax")).andExpect(status().isOk())
                .andExpect(jsonPath("$.department.name").value("Finance and Tax"));
        send(put(DEPTS + "/" + id), owner, etag, Map.of("name", "Again")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DEPARTMENT_VERSION_CONFLICT"));

        // members: replace as a whole
        setMembers(owner, id, org.member1(), org.member2()).andExpect(status().isOk()).andExpect(jsonPath("$.department.memberCount").value(2))
                .andExpect(jsonPath("$.members.length()").value(2));
        setMembers(admin, id, org.member1()).andExpect(status().isOk()).andExpect(jsonPath("$.department.memberCount").value(1))
                .andExpect(jsonPath("$.members[0].email").value(org.member1().email()));
        setMembers(owner, id, other.member1()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        send(put(DEPTS + "/" + id + "/members"), owner, deptEtag(owner, id), Map.of("userIds", List.of(UUID.randomUUID().toString())))
                .andExpect(status().isBadRequest());
        send(put(DEPTS + "/" + id + "/members"), owner, deptEtag(owner, id), Map.of("userIds", List.of(org.member1().id().toString(), org.member1().id().toString())))
                .andExpect(status().isBadRequest());
        assertThat(read(getAs(owner, DEPTS + "/" + id).andExpect(status().isOk())).get("department").get("memberCount").asLong()).as("a refused change changes nothing").isEqualTo(1);

        // list and search
        JsonNode list = read(getAs(owner, DEPTS + "?q=finance").andExpect(status().isOk()));
        assertThat(list.get("totalElements").asLong()).isEqualTo(1);
        assertThat(read(getAs(owner, DEPTS).andExpect(status().isOk())).get("totalElements").asLong()).isGreaterThanOrEqualTo(2);

        // permissions: a member can neither read nor change departments
        getAs(member, DEPTS).andExpect(status().isForbidden());
        getAs(member, DEPTS + "/" + id).andExpect(status().isForbidden());
        send(post(DEPTS), member, null, Map.of("name", "Sneaky")).andExpect(status().isForbidden());
        mvc.perform(get(DEPTS)).andExpect(status().isUnauthorized());

        // another tenant sees nothing of it
        String otherOwner = tok(other.owner());
        getAs(otherOwner, DEPTS + "/" + id).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DEPARTMENT_NOT_FOUND"));
        send(put(DEPTS + "/" + id), otherOwner, etag, Map.of("name", "Hijack")).andExpect(status().isNotFound());
        assertThat(read(getAs(otherOwner, DEPTS).andExpect(status().isOk())).get("totalElements").asLong()).isZero();
        // the same name may exist in another tenant
        send(post(DEPTS), otherOwner, null, Map.of("name", "Finance and Tax")).andExpect(status().isCreated());

        // audit: ids and counts only
        List<String> audits = adminRows("SELECT details_json::text FROM governance.audit_logs WHERE tenant_id = '" + org.tenant()
                + "' AND resource_type = 'DEPARTMENT' AND action = 'DEPARTMENT_MEMBERS_CHANGED' ORDER BY created_at");
        assertThat(audits).hasSize(2);
        assertThat(audits.get(1)).contains("\"added\": 0").contains("\"removed\": 1").doesNotContain(org.member1().email());

        // delete
        send(delete(DEPTS + "/" + id), owner, null, null).andExpect(status().isPreconditionRequired());
        send(delete(DEPTS + "/" + id), owner, "\"1\"", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DEPARTMENT_VERSION_CONFLICT"));
        send(delete(DEPTS + "/" + id), owner, deptEtag(owner, id), null).andExpect(status().isNoContent());
        getAs(owner, DEPTS + "/" + id).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("a department that protects a document cannot be deleted until the document is opened again")
    void departmentInUse() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String kb = createKb(owner, "KB");
        String doc = upload(owner, kb, alpha()).get("documentId").asText();
        String dept = createDept(owner, "Board " + uniq());
        setMembers(owner, dept, org.member1()).andExpect(status().isOk());
        setAccess(owner, doc, "RESTRICTED", List.of(dept(dept))).andExpect(status().isOk());

        send(delete(DEPTS + "/" + dept), owner, deptEtag(owner, dept), null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DEPARTMENT_IN_USE"));
        assertThat(read(getAs(owner, DEPTS + "/" + dept).andExpect(status().isOk())).get("department").get("memberCount").asLong())
                .as("nothing was removed by the refused delete").isEqualTo(1);

        setAccess(owner, doc, "TENANT", List.of()).andExpect(status().isOk());
        send(delete(DEPTS + "/" + dept), owner, deptEtag(owner, dept), null).andExpect(status().isNoContent());
    }

    // ---- document access ----------------------------------------------------------------------------------------------

    @Test
    @DisplayName("document access: defaults, replace with If-Match, validation, permissions, tenant isolation, audit")
    void documentAccessApi() throws Exception {
        Org org = org();
        Org other = org();
        String owner = tok(org.owner());
        String member = tok(org.member1());
        String kb = createKb(owner, "KB");
        JsonNode uploaded = upload(owner, kb, alpha());
        String doc = uploaded.get("documentId").asText();
        assertThat(uploaded.get("accessMode").asText()).as("new documents are open to the tenant").isEqualTo("TENANT");

        ResultActions first = getAs(owner, DOCS + "/" + doc + "/access").andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("TENANT")).andExpect(jsonPath("$.principals.length()").value(0));
        String oldEtag = etagOf(first);

        String dept = createDept(owner, "Team " + uniq());
        ResultActions changed = send(put(DOCS + "/" + doc + "/access"), owner, oldEtag,
                Map.of("mode", "RESTRICTED", "principals", List.of(user(org.member1()), dept(dept)))).andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("RESTRICTED")).andExpect(jsonPath("$.principals.length()").value(2));
        JsonNode result = read(changed);
        assertThat(etagOf(changed)).isNotEqualTo(oldEtag);
        assertThat(result.get("principals").findValuesAsText("type")).containsExactlyInAnyOrder("USER", "DEPARTMENT");
        assertThat(result.toString()).contains(org.member1().email());
        assertThat(read(getAs(owner, DOCS + "/" + doc).andExpect(status().isOk())).get("document").get("accessMode").asText()).isEqualTo("RESTRICTED");

        // stale and missing If-Match
        send(put(DOCS + "/" + doc + "/access"), owner, oldEtag, Map.of("mode", "TENANT", "principals", List.of())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOCUMENT_VERSION_CONFLICT"));
        send(put(DOCS + "/" + doc + "/access"), owner, null, Map.of("mode", "TENANT", "principals", List.of())).andExpect(status().isPreconditionRequired());

        // validation: nothing changes on a refusal
        String now = docEtag(owner, doc);
        send(put(DOCS + "/" + doc + "/access"), owner, now, Map.of("mode", "RESTRICTED", "principals", List.of())).andExpect(status().isBadRequest());
        send(put(DOCS + "/" + doc + "/access"), owner, now, Map.of("mode", "TENANT", "principals", List.of(user(org.member1())))).andExpect(status().isBadRequest());
        send(put(DOCS + "/" + doc + "/access"), owner, now, Map.of("mode", "SECRET", "principals", List.of())).andExpect(status().isBadRequest());
        send(put(DOCS + "/" + doc + "/access"), owner, now, Map.of("mode", "RESTRICTED", "principals", List.of(user(other.member1())))).andExpect(status().isBadRequest());
        send(put(DOCS + "/" + doc + "/access"), owner, now, Map.of("mode", "RESTRICTED", "principals", List.of(dept(UUID.randomUUID().toString())))).andExpect(status().isBadRequest());
        send(put(DOCS + "/" + doc + "/access"), owner, now, Map.of("mode", "RESTRICTED", "principals", List.of(user(org.member1()), user(org.member1())))).andExpect(status().isBadRequest());
        admin("UPDATE identity.tenant_users SET status = 'DEACTIVATED' WHERE user_id = '" + org.reviewer().id() + "'");
        send(put(DOCS + "/" + doc + "/access"), owner, now, Map.of("mode", "RESTRICTED", "principals", List.of(user(org.reviewer())))).andExpect(status().isBadRequest());
        assertThat(docEtag(owner, doc)).as("refused requests do not change the document").isEqualTo(now);
        assertThat(read(getAs(owner, DOCS + "/" + doc + "/access").andExpect(status().isOk())).get("principals").size()).isEqualTo(2);

        // permissions and isolation
        getAs(member, DOCS + "/" + doc + "/access").andExpect(status().isForbidden());
        send(put(DOCS + "/" + doc + "/access"), member, now, Map.of("mode", "TENANT", "principals", List.of())).andExpect(status().isForbidden());
        String otherOwner = tok(other.owner());
        getAs(otherOwner, DOCS + "/" + doc + "/access").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENT_NOT_FOUND"));
        send(put(DOCS + "/" + doc + "/access"), otherOwner, now, Map.of("mode", "TENANT", "principals", List.of())).andExpect(status().isNotFound());
        getAs(owner, DOCS + "/" + UUID.randomUUID() + "/access").andExpect(status().isNotFound());

        // audit: counts only, no names or e-mail addresses
        List<String> audits = adminRows("SELECT details_json::text FROM governance.audit_logs WHERE tenant_id = '" + org.tenant()
                + "' AND action = 'DOCUMENT_ACCESS_CHANGED' AND resource_id = '" + doc + "'");
        assertThat(audits).hasSize(1);
        assertThat(audits.get(0)).contains("\"mode\": \"RESTRICTED\"").contains("\"users\": 1").contains("\"departments\": 1")
                .contains("\"previousMode\": \"TENANT\"").doesNotContain("@");

        // back to open, rules are gone
        send(put(DOCS + "/" + doc + "/access"), owner, now, Map.of("mode", "TENANT", "principals", List.of())).andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("TENANT")).andExpect(jsonPath("$.principals.length()").value(0));
        assertThat(adminRows("SELECT count(*) FROM knowledge.document_acl WHERE document_id = '" + doc + "'").get(0)).isEqualTo("0");
    }

    @Test
    @DisplayName("lists and detail follow the access rule at once: members see only what they may read, managers see all")
    void listsAndDetailFollowAccess() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String adminTok = tok(org.admin());
        String m1 = tok(org.member1());
        String m2 = tok(org.member2());
        String reviewer = tok(org.reviewer());
        String kb = createKb(owner, "KB");
        String open = upload(owner, kb, alpha()).get("documentId").asText();
        String forM1 = upload(owner, kb, alpha()).get("documentId").asText();
        String forDept = upload(owner, kb, alpha()).get("documentId").asText();
        String dept = createDept(owner, "Ops " + uniq());
        setMembers(owner, dept, org.member2()).andExpect(status().isOk());
        setAccess(owner, forM1, "RESTRICTED", List.of(user(org.member1()))).andExpect(status().isOk());
        setAccess(owner, forDept, "RESTRICTED", List.of(dept(dept))).andExpect(status().isOk());

        assertThat(listedDocuments(m1, kb)).containsExactlyInAnyOrder(open, forM1);
        assertThat(listedDocuments(m2, kb)).containsExactlyInAnyOrder(open, forDept);
        assertThat(listedDocuments(reviewer, kb)).containsExactly(open);
        assertThat(listedDocuments(owner, kb)).as("managers see everything to manage it").containsExactlyInAnyOrder(open, forM1, forDept);
        assertThat(listedDocuments(adminTok, kb)).containsExactlyInAnyOrder(open, forM1, forDept);

        getAs(m1, DOCS + "/" + forM1).andExpect(status().isOk());
        getAs(m1, DOCS + "/" + forDept).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENT_NOT_FOUND"));
        getAs(reviewer, DOCS + "/" + forM1).andExpect(status().isNotFound());
        getAs(reviewer, DOCS + "/" + open).andExpect(status().isOk());
        getAs(adminTok, DOCS + "/" + forDept).andExpect(status().isOk());
        getAs(m1, DOCS + "/" + UUID.randomUUID()).andExpect(status().isNotFound());

        // changes show at once
        setMembers(owner, dept, org.member1(), org.member2()).andExpect(status().isOk());
        assertThat(listedDocuments(m1, kb)).as("joined the department").containsExactlyInAnyOrder(open, forM1, forDept);
        setMembers(owner, dept).andExpect(status().isOk());
        assertThat(listedDocuments(m2, kb)).as("left the department").containsExactly(open);
        setAccess(owner, forM1, "TENANT", List.of()).andExpect(status().isOk());
        assertThat(listedDocuments(reviewer, kb)).as("opened again").containsExactlyInAnyOrder(open, forM1);
        admin("UPDATE identity.tenant_users SET status = 'DEACTIVATED' WHERE user_id = '" + org.member2().id() + "'");
        // a deactivated user is rejected by the authentication itself; the rule also gives them nothing
        assertThat(adminRows("SELECT count(*) FROM knowledge.readable_documents('" + org.tenant() + "', '" + org.member2().id() + "')").get(0)).isEqualTo("0");
    }

    // ---- retrieval ----------------------------------------------------------------------------------------------------

    private record Indexed(String kb, String open, String forM1, String forDept, String dept) {}

    /** One knowledge base with an open document, one restricted to member 1 and one restricted to a department of member 2; all indexed. */
    private Indexed indexedKb(Org org, Model model) throws Exception {
        String owner = tok(org.owner());
        String kb = createKb(owner, "Search");
        String open = upload(owner, kb, alpha()).get("documentId").asText();
        String forM1 = upload(owner, kb, alpha()).get("documentId").asText();
        String forDept = upload(owner, kb, alpha()).get("documentId").asText();
        String dept = createDept(owner, "Dept " + uniq());
        setMembers(owner, dept, org.member2()).andExpect(status().isOk());
        setAccess(owner, forM1, "RESTRICTED", List.of(user(org.member1()))).andExpect(status().isOk());
        setAccess(owner, forDept, "RESTRICTED", List.of(dept(dept))).andExpect(status().isOk());
        processAll();
        chooseModel(owner, kb, model.modelId());
        indexAll();
        assertThat(adminRows("SELECT count(*) FROM knowledge.chunk_embeddings WHERE tenant_id = '" + org.tenant() + "'").get(0))
                .as("all three documents are indexed, restricted or not").isNotEqualTo("0");
        return new Indexed(kb, open, forM1, forDept, dept);
    }

    @Test
    @DisplayName("retrieval returns only what the asking user may read; managers get no special view; changes apply at once")
    void retrievalRespectsAccess() throws Exception {
        Org org = org();
        Model model = embeddingModel(org.tenant());
        Indexed ix = indexedKb(org, model);
        String question = "alpha zebra-question-" + uniq();

        assertThat(docIds(ask(org.owner(), org, List.of(ix.kb()), question))).as("owner is on no list").containsExactly(ix.open());
        assertThat(docIds(ask(org.admin(), org, List.of(ix.kb()), question))).containsExactly(ix.open());
        assertThat(docIds(ask(org.member1(), org, List.of(ix.kb()), question))).containsExactlyInAnyOrder(ix.open(), ix.forM1());
        assertThat(docIds(ask(org.member2(), org, List.of(ix.kb()), question))).containsExactlyInAnyOrder(ix.open(), ix.forDept());
        assertThat(docIds(ask(org.reviewer(), org, List.of(ix.kb()), question))).containsExactly(ix.open());

        SearchResponse viaMember1 = ask(org.member1(), org, List.of(ix.kb()), question);
        assertThat(viaMember1.sufficient()).isTrue();
        assertThat(viaMember1.bestScore()).isGreaterThan(0.99);
        var first = viaMember1.results().get(0);
        assertThat(first.rank()).isEqualTo(1);
        assertThat(first.text()).contains("alpha");
        assertThat(first.source().fileName()).endsWith(".txt");
        assertThat(first.source().versionNumber()).isEqualTo(1);
        assertThat(first.source().knowledgeBaseId().toString()).isEqualTo(ix.kb());
        assertThat(first.source().chunkId()).isNotNull();
        assertThat(gateway.inputTypes).as("the question is embedded as a QUERY").contains(EmbeddingRequest.InputType.QUERY);

        // changes apply at once, nothing is cached
        String owner = tok(org.owner());
        setAccess(owner, ix.forM1(), "TENANT", List.of()).andExpect(status().isOk());
        assertThat(docIds(ask(org.reviewer(), org, List.of(ix.kb()), question))).containsExactlyInAnyOrder(ix.open(), ix.forM1());
        setMembers(owner, ix.dept(), org.reviewer()).andExpect(status().isOk());
        assertThat(docIds(ask(org.reviewer(), org, List.of(ix.kb()), question))).containsExactlyInAnyOrder(ix.open(), ix.forM1(), ix.forDept());
        setMembers(owner, ix.dept()).andExpect(status().isOk());
        assertThat(docIds(ask(org.reviewer(), org, List.of(ix.kb()), question))).containsExactlyInAnyOrder(ix.open(), ix.forM1());

        // a deactivated member finds nothing even if the call is made directly (defence in depth)
        admin("UPDATE identity.tenant_users SET status = 'DEACTIVATED' WHERE user_id = '" + org.member1().id() + "'");
        SearchResponse none = ask(org.member1(), org, List.of(ix.kb()), question);
        assertThat(none.results()).isEmpty();
        assertThat(none.sufficient()).isFalse();
        assertThat(none.bestScore()).isNull();

        // archived documents are not found
        String archived = ix.open();
        send(post(DOCS + "/" + archived + "/archive"), owner, docEtag(owner, archived), null).andExpect(status().isOk());
        assertThat(docIds(ask(org.reviewer(), org, List.of(ix.kb()), question))).containsExactly(ix.forM1());
    }

    @Test
    @DisplayName("nothing readable means insufficient evidence, not an error")
    void nothingReadable() throws Exception {
        Org org = org();
        Model model = embeddingModel(org.tenant());
        String owner = tok(org.owner());
        String kb = createKb(owner, "Secret");
        String doc = upload(owner, kb, alpha()).get("documentId").asText();
        setAccess(owner, doc, "RESTRICTED", List.of(user(org.member1()))).andExpect(status().isOk());
        processAll();
        chooseModel(owner, kb, model.modelId());
        indexAll();
        SearchResponse r = ask(org.reviewer(), org, List.of(kb), "alpha anything");
        assertThat(r.results()).isEmpty();
        assertThat(r.sufficient()).isFalse();
        assertThat(ask(org.member1(), org, List.of(kb), "alpha anything").sufficient()).isTrue();
    }

    @Test
    @DisplayName("search endpoint: managers only, tenant isolation, validation, model and knowledge-base problems, provider failures, audit without the question")
    void searchEndpoint() throws Exception {
        Org org = org();
        Org other = org();
        Model model = embeddingModel(org.tenant());
        Indexed ix = indexedKb(org, model);
        String owner = tok(org.owner());
        String member = tok(org.member1());
        String question = "alpha unmistakable-question-" + uniq();

        // who may call it
        send(post("/api/v1/retrieval/search"), member, null, Map.of("knowledgeBaseIds", List.of(ix.kb()), "query", question)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/retrieval/search").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());

        // the happy path: the owner is on no list and sees the open document only
        JsonNode ok = read(send(post("/api/v1/retrieval/search"), owner, null, Map.of("knowledgeBaseIds", List.of(ix.kb()), "query", question, "limit", 5))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sufficient").value(true)));
        assertThat(ok.get("results").size()).isEqualTo(1);
        assertThat(ok.get("results").get(0).get("source").get("documentId").asText()).isEqualTo(ix.open());
        assertThat(gateway.questions).as("the question reached the embedding provider").anyMatch(q -> q.contains("unmistakable"));
        assertThat(ok.toString()).doesNotContain("embedding\":").doesNotContain("objectKey").doesNotContain("storage");

        // tenant isolation: another tenant cannot search this knowledge base, nor can it learn that it exists
        send(post("/api/v1/retrieval/search"), tok(other.owner()), null, Map.of("knowledgeBaseIds", List.of(ix.kb()), "query", question))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("KB_NOT_FOUND"));
        send(post("/api/v1/retrieval/search"), owner, null, Map.of("knowledgeBaseIds", List.of(UUID.randomUUID().toString()), "query", question))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("KB_NOT_FOUND"));

        // validation
        send(post("/api/v1/retrieval/search"), owner, null, Map.of("knowledgeBaseIds", List.of(ix.kb()), "query", "   ")).andExpect(status().isBadRequest());
        send(post("/api/v1/retrieval/search"), owner, null, Map.of("knowledgeBaseIds", List.of(), "query", question)).andExpect(status().isBadRequest());
        send(post("/api/v1/retrieval/search"), owner, null, Map.of("knowledgeBaseIds", List.of(ix.kb()), "query", question, "limit", 21)).andExpect(status().isBadRequest());
        send(post("/api/v1/retrieval/search"), owner, null, Map.of("knowledgeBaseIds", List.of(ix.kb()), "query", "x".repeat(2001))).andExpect(status().isBadRequest());
        send(post("/api/v1/retrieval/search"), owner, null, Map.of("knowledgeBaseIds", List.of(ix.kb(), ix.kb()), "query", question)).andExpect(status().isBadRequest());

        // knowledge-base problems
        String noModel = createKb(owner, "No model");
        send(post("/api/v1/retrieval/search"), owner, null, Map.of("knowledgeBaseIds", List.of(noModel), "query", question))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMBEDDING_MODEL_REQUIRED"));
        Model second = embeddingModel(org.tenant());
        String otherModelKb = createKb(owner, "Other model");
        chooseModel(owner, otherModelKb, second.modelId());
        send(post("/api/v1/retrieval/search"), owner, null, Map.of("knowledgeBaseIds", List.of(ix.kb(), otherModelKb), "query", question))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMBEDDING_MODELS_DIFFER"));
        String toArchive = createKb(owner, "Old");
        send(post(KB_BASE + "/" + toArchive + "/archive"), owner, kbEtag(owner, toArchive), null).andExpect(status().isOk());
        send(post("/api/v1/retrieval/search"), owner, null, Map.of("knowledgeBaseIds", List.of(toArchive), "query", question))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KB_ARCHIVED"));

        // provider problems never turn into an unfiltered search or leak anything
        gateway.failWith.set(GatewayErrorCode.TIMEOUT);
        send(post("/api/v1/retrieval/search"), owner, null, Map.of("knowledgeBaseIds", List.of(ix.kb()), "query", question))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("EMBEDDING_UNAVAILABLE"));
        gateway.failWith.set(GatewayErrorCode.AUTH_FAILED);
        send(post("/api/v1/retrieval/search"), owner, null, Map.of("knowledgeBaseIds", List.of(ix.kb()), "query", question))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMBEDDING_NOT_CONFIGURED"));
        gateway.reset();

        // a disabled model makes the knowledge base unusable, again without a search
        admin("UPDATE ai_model.tenant_model_configs SET enabled = false WHERE config_id = '" + model.configId() + "'");
        send(post("/api/v1/retrieval/search"), owner, null, Map.of("knowledgeBaseIds", List.of(ix.kb()), "query", question))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMBEDDING_NOT_CONFIGURED"));
        admin("UPDATE ai_model.tenant_model_configs SET enabled = true WHERE config_id = '" + model.configId() + "'");

        // audit: counts only, never the question or any text
        List<String> audits = adminRows("SELECT details_json::text FROM governance.audit_logs WHERE tenant_id = '" + org.tenant()
                + "' AND action = 'RETRIEVAL_PERFORMED'");
        assertThat(audits).isNotEmpty();
        assertThat(String.join("\n", audits)).contains("\"knowledgeBases\": 1").contains("\"results\": 1").doesNotContain("unmistakable").doesNotContain("alpha");
    }
}
