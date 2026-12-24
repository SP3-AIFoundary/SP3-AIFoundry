package com.sp3.foundry.platform.document;

import static org.assertj.core.api.Assertions.assertThat;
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
import com.sp3.foundry.platform.document.ChunkSearchRepository.ScoredChunk;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.identity.password.PasswordService;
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
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * End-to-end tests of EPIC-06 against a real PostgreSQL with pgvector: choosing the embedding model of a knowledge base, the
 * indexing worker (batching, INDEXED status, vectors, audit), retry and failure handling, re-index, the model lock, and the
 * internal similarity search with its tenant, knowledge-base, active-document and current-version filters.
 *
 * <p>The provider is a TEST-ONLY fake gateway that returns one-hot vectors chosen by a word in the text ("alpha", "beta",
 * otherwise a third direction). It proves the platform's own wiring, not any real provider: the real NVIDIA adapter is covered
 * by {@code EmbeddingAdaptersTest} (wire format) and still needs a live check. Both workers are switched off; the tests call
 * the processor and the indexer directly so the timing is deterministic. Storage is in memory.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({EmbeddingIndexingIT.TestParts.class})
class EmbeddingIndexingIT {

    private static final TestDatabase DB = TestDatabase.create();
    private static final KeyPair KEY = generateKey();
    private static final String PASSWORD = "Correct-horse-battery-1";
    private static final String KB_BASE = "/api/v1/knowledge-bases";
    private static final String DOCS = "/api/v1/documents";
    private static final int DIMS = 1024;

    /** TEST-ONLY gateway: deterministic one-hot vectors; can be told to fail or to return the wrong size. */
    static final class FakeGateway implements ModelGateway {
        final AtomicReference<GatewayErrorCode> failWith = new AtomicReference<>();
        final List<Integer> batchSizes = Collections.synchronizedList(new ArrayList<>());
        final List<String> modelsSeen = Collections.synchronizedList(new ArrayList<>());
        volatile int dims = DIMS;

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
            batchSizes.add(request.inputs().size());
            modelsSeen.add(target.modelCode());
            List<float[]> vectors = new ArrayList<>();
            for (String text : request.inputs()) {
                vectors.add(vectorFor(text, dims));
            }
            return new EmbeddingResult(vectors, request.inputs().size() * 10L, target.settings().providerCode(), target.modelCode(), 1);
        }

        void reset() {
            failWith.set(null);
            batchSizes.clear();
            modelsSeen.clear();
            dims = DIMS;
        }
    }

    static float[] vectorFor(String text, int dims) {
        float[] v = new float[dims];
        int hot = text.contains("alpha") ? 0 : text.contains("beta") ? 1 : 2;
        v[Math.min(hot, dims - 1)] = 1f;
        return v;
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
        r.add("sp3.indexing.batch-size", () -> "2");
        r.add("sp3.indexing.backoff-seconds", () -> "600");
    }

    @Autowired MockMvc mvc;
    @Autowired IngestionProcessor processor;
    @Autowired DocumentIndexer indexer;
    @Autowired ChunkSearchRepository search;
    @Autowired FakeGateway gateway;
    @Autowired RlsContext rls;
    @Autowired PlatformTransactionManager txManager;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordService passwords;

    record User(UUID id, String email) {}

    record Org(UUID tenant, User owner, User member) {}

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
        return new Org(id, tenantUser(id, "TENANT_OWNER"), tenantUser(id, "TENANT_MEMBER"));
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

    /** A catalogue model plus the tenant's enabled configuration for the given purpose. */
    private Model model(UUID tenant, int dims, String purpose) throws Exception {
        UUID provider = providerId();
        UUID actor = platformUser();
        UUID modelId = UUID.randomUUID();
        UUID configId = UUID.randomUUID();
        String code = "embed-" + uniq();
        boolean embedding = "EMBEDDING".equals(purpose);
        admin("INSERT INTO ai_model.model_catalog (model_id, provider_id, model_code, display_name, status, supports_chat, supports_embedding, "
                        + "embedding_dimensions, created_by, updated_by) VALUES ('" + modelId + "', '" + provider + "', '" + code + "', '" + code
                        + "', 'ACTIVE', " + !embedding + ", " + embedding + ", " + (embedding ? String.valueOf(dims) : "NULL") + ", '" + actor + "', '" + actor + "')",
                "INSERT INTO ai_model.tenant_model_configs (config_id, tenant_id, model_id, purpose, created_by, updated_by) VALUES ('"
                        + configId + "', '" + tenant + "', '" + modelId + "', '" + purpose + "', '" + actor + "', '" + actor + "')");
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

    private String kbEtag(String token, String kb) throws Exception {
        return "\"" + read(getAs(token, KB_BASE + "/" + kb).andExpect(status().isOk())).get("version").asLong() + "\"";
    }

    private ResultActions chooseModel(String token, String kb, UUID modelId) throws Exception {
        return send(put(KB_BASE + "/" + kb + "/embedding-model"), token, kbEtag(token, kb), Map.of("modelId", modelId));
    }

    private JsonNode embeddingStatus(String token, String kb) throws Exception {
        return read(getAs(token, KB_BASE + "/" + kb + "/embedding").andExpect(status().isOk()));
    }

    private String statusOf(String token, String documentId) throws Exception {
        return read(getAs(token, DOCS + "/" + documentId).andExpect(status().isOk())).get("document").get("currentVersion").get("processingStatus").asText();
    }

    private String errorOf(String token, String documentId) throws Exception {
        JsonNode v = read(getAs(token, DOCS + "/" + documentId).andExpect(status().isOk())).get("document").get("currentVersion");
        return v.hasNonNull("errorCode") ? v.get("errorCode").asText() : null;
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

    private static String beta() {
        return "beta " + UUID.randomUUID() + ". " + "This sentence gives the document some length. ".repeat(5);
    }

    private long vectorCount(String documentId) throws Exception {
        return Long.parseLong(adminRows("SELECT count(*) FROM knowledge.chunk_embeddings WHERE document_id = '" + documentId + "'").get(0));
    }

    /** Searches as the organisation's owner, who may read every (open) document of the tenant. */
    private List<ScoredChunk> nearest(Org org, List<UUID> kbs, float[] query, int limit) {
        return new TransactionTemplate(txManager).execute(s -> {
            rls.apply(org.tenant(), null, false);
            return search.nearest(org.tenant(), org.owner().id(), kbs, query, limit, null);
        });
    }

    // ---- tests --------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("choosing a model and indexing: READY waits, then INDEXED with one vector per chunk, in batches, with audit")
    void indexesAfterModelChosen() throws Exception {
        Org org = org();
        Model embed = model(org.tenant(), DIMS, "EMBEDDING");
        String owner = tok(org.owner());
        String kb = createKb(owner, "Indexing");
        // several paragraphs so that there are more chunks than one batch of 2
        String longText = alpha() + "\n\n" + ("alpha paragraph " + "x".repeat(900) + "\n\n").repeat(5);
        String doc = upload(owner, kb, longText).get("documentId").asText();
        processAll();
        assertThat(statusOf(owner, doc)).isEqualTo("READY");
        JsonNode before = embeddingStatus(owner, kb);
        assertThat(before.get("modelChosen").asBoolean()).isFalse();
        assertThat(before.get("documentsWaiting").asLong()).isEqualTo(1);
        indexAll();
        assertThat(statusOf(owner, doc)).as("no model yet: nothing is indexed").isEqualTo("READY");
        assertThat(gateway.batchSizes).isEmpty();

        chooseModel(owner, kb, embed.modelId()).andExpect(status().isOk())
                .andExpect(jsonPath("$.modelChosen").value(true)).andExpect(jsonPath("$.embeddingModel.dimensions").value(DIMS));
        indexAll();

        assertThat(statusOf(owner, doc)).isEqualTo("INDEXED");
        long chunks = read(getAs(owner, DOCS + "/" + doc)).get("document").get("currentVersion").get("chunkCount").asLong();
        assertThat(chunks).isGreaterThan(2);
        assertThat(vectorCount(doc)).isEqualTo(chunks);
        assertThat(gateway.batchSizes).allMatch(n -> n <= 2).hasSize((int) Math.ceil(chunks / 2.0));
        assertThat(gateway.batchSizes.stream().mapToInt(Integer::intValue).sum()).isEqualTo((int) chunks);
        JsonNode after = embeddingStatus(owner, kb);
        assertThat(after.get("documentsIndexed").asLong()).isEqualTo(1);
        assertThat(after.get("documentsWaiting").asLong()).isZero();
        assertThat(adminRows("SELECT action FROM governance.audit_logs WHERE resource_id = '" + doc + "' ORDER BY created_at"))
                .contains("DOCUMENT_UPLOADED", "INGESTION_COMPLETED", "INDEXING_COMPLETED");
        assertThat(adminRows("SELECT details_json::text FROM governance.audit_logs WHERE resource_id = '" + doc + "' AND action = 'INDEXING_COMPLETED'").get(0))
                .doesNotContain("alpha");
    }

    @Test
    @DisplayName("choosing a model: permissions, If-Match, purpose, size and tenant rules, archived base, and the lock")
    void chooseModelRules() throws Exception {
        Org org = org();
        Org other = org();
        Model embed = model(org.tenant(), DIMS, "EMBEDDING");
        Model embed2 = model(org.tenant(), DIMS, "EMBEDDING");
        Model small = model(org.tenant(), 768, "EMBEDDING");
        Model chat = model(org.tenant(), DIMS, "CHAT");
        Model foreign = model(other.tenant(), DIMS, "EMBEDDING");
        String owner = tok(org.owner());
        String member = tok(org.member());
        String kb = createKb(owner, "Rules");

        getAs(member, KB_BASE + "/" + kb + "/embedding").andExpect(status().isOk());
        send(put(KB_BASE + "/" + kb + "/embedding-model"), member, kbEtag(owner, kb), Map.of("modelId", embed.modelId())).andExpect(status().isForbidden());
        mvc.perform(put(KB_BASE + "/" + kb + "/embedding-model").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        send(put(KB_BASE + "/" + kb + "/embedding-model"), owner, null, Map.of("modelId", embed.modelId())).andExpect(status().isPreconditionRequired());
        send(put(KB_BASE + "/" + kb + "/embedding-model"), owner, "\"999\"", Map.of("modelId", embed.modelId())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KB_VERSION_CONFLICT"));
        for (Model unusable : new Model[] {small, chat, foreign}) {
            chooseModel(owner, kb, unusable.modelId()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        chooseModel(owner, kb, UUID.randomUUID()).andExpect(status().isBadRequest());
        send(put(KB_BASE + "/" + kb + "/embedding-model"), owner, kbEtag(owner, kb), Map.of()).andExpect(status().isBadRequest());

        chooseModel(owner, kb, embed.modelId()).andExpect(status().isOk());
        chooseModel(owner, kb, embed.modelId()).andExpect(status().isOk());   // same model again: no change
        chooseModel(owner, kb, embed2.modelId()).andExpect(status().isOk());   // no vectors yet: may change

        String doc = upload(owner, kb, alpha()).get("documentId").asText();
        processAll();
        indexAll();
        assertThat(statusOf(owner, doc)).isEqualTo("INDEXED");
        chooseModel(owner, kb, embed2.modelId()).andExpect(status().isOk());   // same model as now
        chooseModel(owner, kb, embed.modelId()).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMBEDDING_MODEL_LOCKED"));

        // an archived knowledge base cannot be changed
        String kb2 = createKb(owner, "Archived");
        send(post(KB_BASE + "/" + kb2 + "/archive"), owner, kbEtag(owner, kb2), null).andExpect(status().isOk());
        chooseModel(owner, kb2, embed.modelId()).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KB_ARCHIVED"));
        getAs(tok(other.owner()), KB_BASE + "/" + kb + "/embedding").andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("re-index: vectors are rebuilt with the same or a new model; a model is required")
    void reindex() throws Exception {
        Org org = org();
        Model first = model(org.tenant(), DIMS, "EMBEDDING");
        Model second = model(org.tenant(), DIMS, "EMBEDDING");
        String owner = tok(org.owner());
        String kb = createKb(owner, "Reindex");
        send(post(KB_BASE + "/" + kb + "/reindex"), owner, kbEtag(owner, kb), null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMBEDDING_MODEL_REQUIRED"));

        chooseModel(owner, kb, first.modelId()).andExpect(status().isOk());
        String doc = upload(owner, kb, alpha()).get("documentId").asText();
        processAll();
        indexAll();
        assertThat(statusOf(owner, doc)).isEqualTo("INDEXED");
        assertThat(adminRows("SELECT DISTINCT embedding_model_code FROM knowledge.chunk_embeddings WHERE document_id = '" + doc + "'")).hasSize(1);

        send(post(KB_BASE + "/" + kb + "/reindex"), owner, "\"999\"", null).andExpect(status().isConflict());
        send(post(KB_BASE + "/" + kb + "/reindex"), tok(org.member()), kbEtag(owner, kb), null).andExpect(status().isForbidden());

        // same model: vectors go away and come back
        send(post(KB_BASE + "/" + kb + "/reindex"), owner, kbEtag(owner, kb), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.documentsIndexed").value(0)).andExpect(jsonPath("$.documentsWaiting").value(1));
        assertThat(vectorCount(doc)).isZero();
        assertThat(statusOf(owner, doc)).isEqualTo("READY");
        indexAll();
        assertThat(statusOf(owner, doc)).isEqualTo("INDEXED");

        // new model: the model changes and every vector is rebuilt with it
        gateway.modelsSeen.clear();
        send(post(KB_BASE + "/" + kb + "/reindex"), owner, kbEtag(owner, kb), Map.of("modelId", second.modelId())).andExpect(status().isOk())
                .andExpect(jsonPath("$.embeddingModel.modelId").value(second.modelId().toString()));
        indexAll();
        assertThat(statusOf(owner, doc)).isEqualTo("INDEXED");
        assertThat(gateway.modelsSeen).isNotEmpty().doesNotHaveDuplicates().hasSize(1);
        assertThat(adminRows("SELECT DISTINCT embedding_model_code FROM knowledge.chunk_embeddings WHERE document_id = '" + doc + "'"))
                .containsExactlyElementsOf(gateway.modelsSeen);
        assertThat(adminRows("SELECT details_json::text FROM governance.audit_logs WHERE resource_id = '" + kb + "' AND action = 'KB_REINDEX_REQUESTED' ORDER BY created_at DESC").get(0))
                .contains("\"modelChanged\": true");
    }

    @Test
    @DisplayName("failures: transient errors wait and retry; operator errors fail with a safe code; a failed document can be retried")
    void failuresAndRetry() throws Exception {
        Org org = org();
        Model embed = model(org.tenant(), DIMS, "EMBEDDING");
        String owner = tok(org.owner());
        String kb = createKb(owner, "Failures");
        chooseModel(owner, kb, embed.modelId()).andExpect(status().isOk());
        String doc = upload(owner, kb, alpha()).get("documentId").asText();
        processAll();

        // transient: stays READY, waits, then succeeds
        gateway.failWith.set(GatewayErrorCode.TIMEOUT);
        indexAll();
        assertThat(statusOf(owner, doc)).isEqualTo("READY");
        assertThat(adminRows("SELECT index_attempts || '/' || (index_next_attempt_at > now()) FROM knowledge.document_versions WHERE document_id = '" + doc + "'"))
                .containsExactly("1/true");
        indexAll();
        assertThat(gateway.batchSizes).as("not retried before the delay has passed").isEmpty();
        gateway.failWith.set(null);
        admin("UPDATE knowledge.document_versions SET index_next_attempt_at = now() WHERE document_id = '" + doc + "'");
        indexAll();
        assertThat(statusOf(owner, doc)).isEqualTo("INDEXED");

        // operator problem: fails at once, visible, audited, without file content
        String doc2 = upload(owner, kb, beta()).get("documentId").asText();
        processAll();
        gateway.failWith.set(GatewayErrorCode.AUTH_FAILED);
        indexAll();
        assertThat(statusOf(owner, doc2)).isEqualTo("FAILED");
        assertThat(errorOf(owner, doc2)).isEqualTo("EMBEDDING_NOT_CONFIGURED");
        assertThat(adminRows("SELECT details_json::text FROM governance.audit_logs WHERE resource_id = '" + doc2 + "' AND action = 'INDEXING_FAILED'").get(0))
                .contains("EMBEDDING_NOT_CONFIGURED").doesNotContain("beta");

        // retry: fixed provider, document is processed again and indexed
        gateway.failWith.set(null);
        send(post(DOCS + "/" + doc2 + "/retry"), owner, null, null).andExpect(status().isOk());
        processAll();
        indexAll();
        assertThat(statusOf(owner, doc2)).isEqualTo("INDEXED");

        // a request the provider refuses, and an answer of the wrong size
        String doc3 = upload(owner, kb, beta()).get("documentId").asText();
        processAll();
        gateway.failWith.set(GatewayErrorCode.BAD_REQUEST);
        indexAll();
        assertThat(errorOf(owner, doc3)).isEqualTo("EMBEDDING_FAILED");
        gateway.failWith.set(null);
        send(post(DOCS + "/" + doc3 + "/retry"), owner, null, null).andExpect(status().isOk());
        processAll();
        gateway.dims = 8;
        indexAll();
        assertThat(errorOf(owner, doc3)).isEqualTo("EMBEDDING_DIMENSION_MISMATCH");
        assertThat(vectorCount(doc3)).isZero();
    }

    @Test
    @DisplayName("not indexed: archived documents, archived knowledge bases, disabled models")
    void notIndexedWhenNotDue() throws Exception {
        Org org = org();
        Model embed = model(org.tenant(), DIMS, "EMBEDDING");
        String owner = tok(org.owner());
        String kb = createKb(owner, "Skips");
        String archived = upload(owner, kb, alpha()).get("documentId").asText();
        String kept = upload(owner, kb, beta()).get("documentId").asText();
        processAll();
        JsonNode archivedDoc = read(getAs(owner, DOCS + "/" + archived)).get("document");
        send(post(DOCS + "/" + archived + "/archive"), owner, "\"" + archivedDoc.get("version").asLong() + "\"", null).andExpect(status().isOk());

        admin("UPDATE ai_model.tenant_model_configs SET enabled = false WHERE config_id = '" + embed.configId() + "'");
        chooseModel(owner, kb, embed.modelId()).andExpect(status().isBadRequest());   // disabled model cannot be chosen
        admin("UPDATE ai_model.tenant_model_configs SET enabled = true WHERE config_id = '" + embed.configId() + "'");
        chooseModel(owner, kb, embed.modelId()).andExpect(status().isOk());
        admin("UPDATE ai_model.tenant_model_configs SET enabled = false WHERE config_id = '" + embed.configId() + "'");
        indexAll();
        assertThat(statusOf(owner, kept)).as("model disabled since: nothing runs").isEqualTo("READY");
        assertThat(embeddingStatus(owner, kb).get("modelUnavailable").asBoolean()).isTrue();
        admin("UPDATE ai_model.tenant_model_configs SET enabled = true WHERE config_id = '" + embed.configId() + "'");
        indexAll();
        assertThat(statusOf(owner, kept)).isEqualTo("INDEXED");
        assertThat(statusOf(owner, archived)).isEqualTo("READY");
        assertThat(vectorCount(archived)).isZero();
    }

    @Test
    @DisplayName("search: nearest chunks first, only the tenant's, active knowledge bases, active documents and current versions")
    void similaritySearch() throws Exception {
        Org org = org();
        Org other = org();
        Model embed = model(org.tenant(), DIMS, "EMBEDDING");
        Model otherEmbed = model(other.tenant(), DIMS, "EMBEDDING");
        String owner = tok(org.owner());
        String otherOwner = tok(other.owner());
        String kb = createKb(owner, "Search");
        String kb2 = createKb(owner, "Search two");
        String otherKb = createKb(otherOwner, "Search other");
        chooseModel(owner, kb, embed.modelId()).andExpect(status().isOk());
        chooseModel(owner, kb2, embed.modelId()).andExpect(status().isOk());
        chooseModel(otherOwner, otherKb, otherEmbed.modelId()).andExpect(status().isOk());

        String alphaDoc = upload(owner, kb, alpha()).get("documentId").asText();
        String betaDoc = upload(owner, kb, beta()).get("documentId").asText();
        String inOtherBase = upload(owner, kb2, alpha()).get("documentId").asText();
        String foreign = upload(otherOwner, otherKb, alpha()).get("documentId").asText();
        processAll();
        indexAll();
        for (String d : new String[] {alphaDoc, betaDoc, inOtherBase}) {
            assertThat(statusOf(owner, d)).isEqualTo("INDEXED");
        }
        assertThat(statusOf(otherOwner, foreign)).isEqualTo("INDEXED");

        float[] queryAlpha = vectorFor("alpha", DIMS);
        UUID kbId = UUID.fromString(kb);
        List<ScoredChunk> hits = nearest(org, List.of(kbId), queryAlpha, 10);
        assertThat(hits).hasSize(2);
        assertThat(hits.get(0).documentId().toString()).isEqualTo(alphaDoc);
        assertThat(hits.get(0).cosineDistance()).isLessThan(0.0001);
        assertThat(hits.get(1).documentId().toString()).isEqualTo(betaDoc);
        assertThat(hits.get(1).cosineDistance()).isGreaterThan(0.9);
        assertThat(hits.get(0).knowledgeBaseId()).isEqualTo(kbId);
        assertThat(hits.get(0).content()).contains("alpha");
        assertThat(nearest(org, List.of(kbId), queryAlpha, 1)).hasSize(1);

        // only the asked-for knowledge bases of the caller's tenant
        assertThat(nearest(org, List.of(kbId, UUID.fromString(kb2)), queryAlpha, 10)).hasSize(3);
        assertThat(nearest(org, List.of(UUID.fromString(otherKb)), queryAlpha, 10)).as("another tenant's base").isEmpty();
        assertThat(nearest(other, List.of(kbId), queryAlpha, 10)).as("asked as the other tenant").isEmpty();

        // archived document and archived knowledge base drop out
        JsonNode betaJson = read(getAs(owner, DOCS + "/" + betaDoc)).get("document");
        send(post(DOCS + "/" + betaDoc + "/archive"), owner, "\"" + betaJson.get("version").asLong() + "\"", null).andExpect(status().isOk());
        assertThat(nearest(org, List.of(kbId), queryAlpha, 10)).extracting(c -> c.documentId().toString()).containsExactly(alphaDoc);
        send(post(KB_BASE + "/" + kb2 + "/archive"), owner, kbEtag(owner, kb2), null).andExpect(status().isOk());
        assertThat(nearest(org, List.of(UUID.fromString(kb2)), queryAlpha, 10)).isEmpty();

        // a new version replaces the old one in search as soon as it is current, even before it is indexed
        mvc.perform(multipart(DOCS + "/" + alphaDoc + "/versions")
                        .file(new MockMultipartFile("file", "v2.txt", "text/plain", alpha().getBytes(StandardCharsets.UTF_8)))
                        .header("Authorization", "Bearer " + owner).header("If-Match", "\"" + read(getAs(owner, DOCS + "/" + alphaDoc)).get("document").get("version").asLong() + "\""))
                .andExpect(status().isOk());
        assertThat(nearest(org, List.of(kbId), queryAlpha, 10)).isEmpty();
        processAll();
        indexAll();
        assertThat(nearest(org, List.of(kbId), queryAlpha, 10)).hasSize(1);
        assertThat(nearest(org, List.of(kbId), queryAlpha, 10).get(0).versionId().toString())
                .isEqualTo(adminRows("SELECT current_version_id FROM knowledge.documents WHERE document_id = '" + alphaDoc + "'").get(0));
    }
}
