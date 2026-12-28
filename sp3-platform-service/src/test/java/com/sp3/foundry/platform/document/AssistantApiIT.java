package com.sp3.foundry.platform.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * End-to-end tests of EPIC-08 against a real PostgreSQL with pgvector: assistants, drafts and versions, publishing and its
 * blockers, archive and restore, who may use an assistant (roles and departments), the list of available assistants, the
 * playground, audit entries, and tenant isolation, with two tenants and the roles owner, admin, member and reviewer.
 *
 * <p>This class lives in the {@code document} package because the playground tests need the package-private ingestion and
 * indexing classes, and it reuses the test-only fake embedding gateway and in-memory storage of
 * {@link AccessAndRetrievalApiIT}. The fake gateway returns one-hot vectors chosen by a word in the text ("alpha", "beta"): it
 * proves the platform's own wiring and filters, not retrieval quality or any real provider. No chat model is ever called.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({AccessAndRetrievalApiIT.TestParts.class})
class AssistantApiIT {

    private static final TestDatabase DB = TestDatabase.create();
    private static final KeyPair KEY = generateKey();
    private static final String PASSWORD = "Correct-horse-battery-1";
    private static final String ASSISTANTS = "/api/v1/assistants";
    private static final String KB_BASE = "/api/v1/knowledge-bases";
    private static final String DEPTS = "/api/v1/departments";
    private static final int DIMS = 1024;
    private static final String SECRET_INSTRUCTIONS = "Always answer politely and never mention the secret-word-" + UUID.randomUUID();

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
        r.add("sp3.assistants.max-per-tenant", () -> "6");
    }

    @Autowired MockMvc mvc;
    @Autowired IngestionProcessor processor;
    @Autowired DocumentIndexer indexer;
    @Autowired AccessAndRetrievalApiIT.FakeGateway gateway;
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
                        + id + "', 'TESTEMB', 'Test provider', 'ACTIVE', '" + actor + "', now(), '" + actor + "', '" + actor + "')",
                "INSERT INTO ai_model.provider_secret_refs (provider_id, secret_resource_name, created_by, updated_by) VALUES ('"
                        + id + "', 'env:SP3_TEST_EMBED_KEY', '" + actor + "', '" + actor + "')");
        return id;
    }

    private Model model(UUID tenant, boolean chat) throws Exception {
        UUID provider = providerId();
        UUID actor = platformUser();
        UUID modelId = UUID.randomUUID();
        UUID configId = UUID.randomUUID();
        String code = (chat ? "chat-" : "embed-") + uniq();
        admin("INSERT INTO ai_model.model_catalog (model_id, provider_id, model_code, display_name, status, supports_chat, supports_embedding, "
                        + "embedding_dimensions, created_by, updated_by) VALUES ('" + modelId + "', '" + provider + "', '" + code + "', '" + code
                        + "', 'ACTIVE', " + chat + ", " + !chat + ", " + (chat ? "NULL" : String.valueOf(DIMS)) + ", '" + actor + "', '" + actor + "')",
                "INSERT INTO ai_model.tenant_model_configs (config_id, tenant_id, model_id, purpose, created_by, updated_by) VALUES ('"
                        + configId + "', '" + tenant + "', '" + modelId + "', '" + (chat ? "CHAT" : "EMBEDDING") + "', '" + actor + "', '" + actor + "')");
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

    private String kbEtag(String token, String kb) throws Exception {
        return "\"" + read(getAs(token, KB_BASE + "/" + kb).andExpect(status().isOk())).get("version").asLong() + "\"";
    }

    /** A knowledge base with an embedding model chosen (no documents). */
    private String kbWithModel(String token, Model embedding) throws Exception {
        String kb = createKb(token, "Base");
        send(put(KB_BASE + "/" + kb + "/embedding-model"), token, kbEtag(token, kb), Map.of("modelId", embedding.modelId()))
                .andExpect(status().isOk());
        return kb;
    }

    private JsonNode upload(String token, String kb, String text) throws Exception {
        return read(mvc.perform(multipart(KB_BASE + "/" + kb + "/documents")
                        .file(new MockMultipartFile("file", "doc-" + uniq() + ".txt", "text/plain", text.getBytes(StandardCharsets.UTF_8)))
                        .header("Authorization", "Bearer " + token)).andExpect(status().isCreated()));
    }

    private String createDept(String token, String name) throws Exception {
        return read(send(post(DEPTS), token, null, Map.of("name", name)).andExpect(status().isCreated())).get("department").get("departmentId").asText();
    }

    private ResultActions setMembers(String token, String dept, User... members) throws Exception {
        String etag = etagOf(getAs(token, DEPTS + "/" + dept).andExpect(status().isOk()));
        return send(put(DEPTS + "/" + dept + "/members"), token, etag,
                Map.of("userIds", java.util.Arrays.stream(members).map(m -> m.id().toString()).toList()));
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

    // ---- assistant helpers --------------------------------------------------------------------------------------------

    private JsonNode createAssistant(String token, String name) throws Exception {
        return read(send(post(ASSISTANTS), token, null, Map.of("name", name, "description", "Helps with " + name)).andExpect(status().isCreated()));
    }

    private String etag(String token, String id) throws Exception {
        return etagOf(getAs(token, ASSISTANTS + "/" + id).andExpect(status().isOk()));
    }

    private JsonNode detail(String token, String id) throws Exception {
        return read(getAs(token, ASSISTANTS + "/" + id).andExpect(status().isOk()));
    }

    private static Map<String, Object> config(String name, String instructions, UUID chatModel, List<String> kbs) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("description", "Description of " + name);
        m.put("instructions", instructions);
        m.put("modelId", chatModel);
        m.put("knowledgeBaseIds", kbs);
        return m;
    }

    private ResultActions edit(String token, String id, Map<String, Object> body) throws Exception {
        return send(put(ASSISTANTS + "/" + id), token, etag(token, id), body);
    }

    private ResultActions act(String token, String id, String action) throws Exception {
        return send(post(ASSISTANTS + "/" + id + "/" + action), token, etag(token, id), null);
    }

    /** Creates an assistant, completes its draft and publishes it. Returns its id. */
    private String publishedAssistant(String token, String name, Model chat, String... kbs) throws Exception {
        String id = createAssistant(token, name).get("summary").get("assistantId").asText();
        edit(token, id, config(name, SECRET_INSTRUCTIONS, chat.modelId(), List.of(kbs))).andExpect(status().isOk());
        act(token, id, "publish").andExpect(status().isOk()).andExpect(jsonPath("$.summary.status").value("PUBLISHED"));
        return id;
    }

    private Set<String> available(String token) throws Exception {
        JsonNode list = read(getAs(token, ASSISTANTS + "/available").andExpect(status().isOk()));
        return StreamSupport.stream(list.spliterator(), false).map(a -> a.get("assistantId").asText()).collect(Collectors.toSet());
    }

    private String roleId(String code) throws Exception {
        return adminRows("SELECT role_id FROM identity.roles WHERE code = '" + code + "'").get(0);
    }

    private ResultActions setAccess(String token, String id, String mode, List<Map<String, Object>> principals) throws Exception {
        String etag = etagOf(getAs(token, ASSISTANTS + "/" + id + "/access").andExpect(status().isOk()));
        return send(put(ASSISTANTS + "/" + id + "/access"), token, etag, Map.of("mode", mode, "principals", principals));
    }

    private static Map<String, Object> role(String id) {
        return Map.of("type", "ROLE", "id", id);
    }

    private static Map<String, Object> dept(String id) {
        return Map.of("type", "DEPARTMENT", "id", id);
    }

    private List<String> audits(UUID tenant, String actionPrefix) throws Exception {
        return adminRows("SELECT action || ' ' || details_json::text FROM governance.audit_logs WHERE tenant_id = '" + tenant
                + "' AND action LIKE '" + actionPrefix + "%' ORDER BY created_at");
    }

    // ---- create, list, permissions ------------------------------------------------------------------------------------

    @Test
    @DisplayName("create and list: validation, name rules, limit, permissions, authentication")
    void createAndList() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String admin = tok(org.admin());
        String member = tok(org.member1());

        ResultActions created = send(post(ASSISTANTS), owner, null, Map.of("name", "  Support Helper ", "description", "Answers questions"))
                .andExpect(status().isCreated());
        JsonNode body = read(created);
        String id = body.get("summary").get("assistantId").asText();
        assertThat(body.get("summary").get("name").asText()).isEqualTo("Support Helper");
        assertThat(body.get("summary").get("status").asText()).isEqualTo("DRAFT");
        assertThat(body.get("summary").get("accessMode").asText()).as("H-04: open to everybody once published").isEqualTo("ALL");
        assertThat(body.get("published").isNull()).isTrue();
        assertThat(body.get("draft").get("versionNumber").asInt()).isEqualTo(1);
        assertThat(body.get("draft").get("state").asText()).isEqualTo("DRAFT");
        assertThat(body.get("draftIssues").size()).as("an empty draft is far from ready").isGreaterThanOrEqualTo(3);
        assertThat(etagOf(created)).isEqualTo("\"" + body.get("summary").get("version").asLong() + "\"");
        assertThat(created.andReturn().getResponse().getHeader("Location")).endsWith(ASSISTANTS + "/" + id);

        send(post(ASSISTANTS), admin, null, Map.of("name", "SUPPORT helper")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_NAME_CONFLICT"));
        send(post(ASSISTANTS), owner, null, Map.of("name", "   ")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        send(post(ASSISTANTS), owner, null, Map.of("name", "x".repeat(101))).andExpect(status().isBadRequest());
        send(post(ASSISTANTS), owner, null, Map.of("name", "Bad\nName")).andExpect(status().isBadRequest());
        send(post(ASSISTANTS), owner, null, Map.of("name", "Long description", "description", "d".repeat(501))).andExpect(status().isBadRequest());

        // list and search
        JsonNode page = read(getAs(owner, ASSISTANTS + "?q=support").andExpect(status().isOk()));
        assertThat(page.get("totalElements").asLong()).isEqualTo(1);
        assertThat(page.get("items").get(0).get("hasDraft").asBoolean()).isTrue();
        assertThat(page.get("items").get(0).get("needsAttention").asBoolean()).isFalse();
        getAs(owner, ASSISTANTS + "?q=%25").andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        getAs(owner, ASSISTANTS + "?status=NOPE").andExpect(status().isBadRequest());
        getAs(owner, ASSISTANTS + "?size=101").andExpect(status().isBadRequest());

        // permissions: members and reviewers cannot manage; nobody without a token can do anything
        getAs(member, ASSISTANTS).andExpect(status().isForbidden());
        getAs(member, ASSISTANTS + "/" + id).andExpect(status().isForbidden());
        send(post(ASSISTANTS), member, null, Map.of("name", "Nope")).andExpect(status().isForbidden());
        getAs(tok(org.reviewer()), ASSISTANTS).andExpect(status().isForbidden());
        mvc.perform(get(ASSISTANTS)).andExpect(status().isUnauthorized());
        mvc.perform(get(ASSISTANTS + "/available")).andExpect(status().isUnauthorized());

        // the limit (set to 6 for these tests): archived assistants do not count
        for (int i = 0; i < 5; i++) {
            createAssistant(owner, "Filler " + i);
        }
        send(post(ASSISTANTS), owner, null, Map.of("name", "One too many")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_LIMIT_REACHED"));
        act(owner, id, "archive").andExpect(status().isOk());
        createAssistant(owner, "Fits now");
    }

    // ---- editing and publishing ---------------------------------------------------------------------------------------

    @Test
    @DisplayName("draft editing: If-Match, validation of every field, models and knowledge bases of this tenant only, no-op changes")
    void draftEditing() throws Exception {
        Org org = org();
        Org other = org();
        String owner = tok(org.owner());
        Model chat = model(org.tenant(), true);
        Model embed = model(org.tenant(), false);
        String kb = kbWithModel(owner, embed);
        String id = createAssistant(owner, "Editor").get("summary").get("assistantId").asText();
        Map<String, Object> good = config("Editor", SECRET_INSTRUCTIONS, chat.modelId(), List.of(kb));

        // If-Match is required, checked and refreshed
        send(put(ASSISTANTS + "/" + id), owner, null, good).andExpect(status().isPreconditionRequired()).andExpect(jsonPath("$.code").value("IF_MATCH_REQUIRED"));
        send(put(ASSISTANTS + "/" + id), owner, "\"abc\"", good).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_IF_MATCH"));
        String stale = etag(owner, id);
        ResultActions saved = send(put(ASSISTANTS + "/" + id), owner, stale, good).andExpect(status().isOk());
        assertThat(etagOf(saved)).isNotEqualTo(stale);
        JsonNode draft = read(saved).get("draft");
        assertThat(draft.get("instructions").asText()).isEqualTo(SECRET_INSTRUCTIONS);
        assertThat(draft.get("model").get("available").asBoolean()).isTrue();
        assertThat(draft.get("knowledgeBases").get(0).get("knowledgeBaseId").asText()).isEqualTo(kb);
        assertThat(draft.get("retrievalLimit").asInt()).as("default").isEqualTo(8);
        send(put(ASSISTANTS + "/" + id), owner, stale, good).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_VERSION_CONFLICT"));

        // a request that changes nothing changes nothing (the ETag stays)
        String now = etag(owner, id);
        assertThat(etagOf(send(put(ASSISTANTS + "/" + id), owner, now, good).andExpect(status().isOk()))).isEqualTo(now);

        // field validation
        Map<String, Object> bad = new LinkedHashMap<>(good);
        bad.put("temperature", 1.5);
        edit(owner, id, bad).andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("temperature"));
        bad.put("temperature", 0.123);
        edit(owner, id, bad).andExpect(status().isBadRequest());
        bad = new LinkedHashMap<>(good);
        bad.put("retrievalLimit", 21);
        edit(owner, id, bad).andExpect(status().isBadRequest());
        bad.put("retrievalLimit", 0);
        edit(owner, id, bad).andExpect(status().isBadRequest());
        bad = new LinkedHashMap<>(good);
        bad.put("minSimilarity", 1.2);
        edit(owner, id, bad).andExpect(status().isBadRequest());
        bad = new LinkedHashMap<>(good);
        bad.put("maxOutputTokens", 0);
        edit(owner, id, bad).andExpect(status().isBadRequest());
        bad = new LinkedHashMap<>(good);
        bad.put("instructions", "i".repeat(4001));
        edit(owner, id, bad).andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("instructions"));
        bad = new LinkedHashMap<>(good);
        bad.put("abstainMessage", "a".repeat(501));
        edit(owner, id, bad).andExpect(status().isBadRequest());
        bad = new LinkedHashMap<>(good);
        bad.put("instructions", "bell\u0007character");
        edit(owner, id, bad).andExpect(status().isBadRequest());
        bad = new LinkedHashMap<>(good);
        bad.put("knowledgeBaseIds", List.of(kb, kb));
        edit(owner, id, bad).andExpect(status().isBadRequest());
        List<String> eleven = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            eleven.add(UUID.randomUUID().toString());
        }
        bad.put("knowledgeBaseIds", eleven);
        edit(owner, id, bad).andExpect(status().isBadRequest());

        // references: an embedding-only model, a model of nobody, a knowledge base of another tenant or an archived one are refused
        bad = new LinkedHashMap<>(good);
        bad.put("modelId", embed.modelId());
        edit(owner, id, bad).andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("modelId"));
        bad.put("modelId", UUID.randomUUID());
        edit(owner, id, bad).andExpect(status().isBadRequest());
        Model otherChat = model(other.tenant(), true);
        bad.put("modelId", otherChat.modelId());
        edit(owner, id, bad).andExpect(status().isBadRequest());
        String otherKb = kbWithModel(tok(other.owner()), model(other.tenant(), false));
        bad = new LinkedHashMap<>(good);
        bad.put("knowledgeBaseIds", List.of(otherKb));
        edit(owner, id, bad).andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("knowledgeBaseIds"));
        String archivedKb = kbWithModel(owner, embed);
        send(post(KB_BASE + "/" + archivedKb + "/archive"), owner, kbEtag(owner, archivedKb), null).andExpect(status().isOk());
        bad.put("knowledgeBaseIds", List.of(archivedKb));
        edit(owner, id, bad).andExpect(status().isBadRequest());
        assertThat(detail(owner, id).get("draft").get("knowledgeBases").size()).as("refused changes change nothing").isEqualTo(1);

        // a name that another assistant has
        createAssistant(owner, "Taken Name");
        bad = new LinkedHashMap<>(good);
        bad.put("name", "TAKEN name");
        edit(owner, id, bad).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_NAME_CONFLICT"));

        // optional settings are stored and can be cleared again
        Map<String, Object> full = new LinkedHashMap<>(good);
        full.put("maxOutputTokens", 800);
        full.put("temperature", 0.2);
        full.put("retrievalLimit", 5);
        full.put("minSimilarity", 0.35);
        full.put("abstainMessage", "I could not find that.");
        JsonNode withOptions = read(edit(owner, id, full).andExpect(status().isOk())).get("draft");
        assertThat(withOptions.get("maxOutputTokens").asInt()).isEqualTo(800);
        assertThat(withOptions.get("temperature").asDouble()).isEqualTo(0.2);
        assertThat(withOptions.get("retrievalLimit").asInt()).isEqualTo(5);
        assertThat(withOptions.get("minSimilarity").asDouble()).isEqualTo(0.35);
        assertThat(withOptions.get("abstainMessage").asText()).isEqualTo("I could not find that.");
        JsonNode cleared = read(edit(owner, id, good).andExpect(status().isOk())).get("draft");
        assertThat(cleared.get("maxOutputTokens").isNull()).isTrue();
        assertThat(cleared.get("temperature").isNull()).isTrue();
        assertThat(cleared.get("minSimilarity").isNull()).isTrue();
        assertThat(cleared.get("abstainMessage").isNull()).isTrue();
        assertThat(cleared.get("retrievalLimit").asInt()).isEqualTo(8);
    }

    @Test
    @DisplayName("publish: every blocker is reported, then publishing makes the draft live; versions are history; audit has no text")
    void publishAndVersions() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String admin = tok(org.admin());
        Model chat = model(org.tenant(), true);
        Model embed = model(org.tenant(), false);
        String kb = kbWithModel(owner, embed);
        String id = createAssistant(owner, "Publisher").get("summary").get("assistantId").asText();

        // nothing configured yet: three blockers are listed together
        act(owner, id, "publish").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_NOT_READY"))
                .andExpect(jsonPath("$.details.length()").value(3));
        // a knowledge base that has no embedding model yet blocks too
        String bareKb = createKb(owner, "Bare");
        edit(owner, id, config("Publisher", SECRET_INSTRUCTIONS, chat.modelId(), List.of(bareKb))).andExpect(status().isOk());
        JsonNode issues = detail(owner, id).get("draftIssues");
        assertThat(issues).hasSize(1);
        assertThat(issues.get(0).get("code").asText()).isEqualTo("KB_NO_EMBEDDING_MODEL");
        act(owner, id, "publish").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_NOT_READY"));
        // two bases with different embedding models cannot be searched together
        Model otherEmbed = model(org.tenant(), false);
        String kb2 = kbWithModel(owner, otherEmbed);
        edit(owner, id, config("Publisher", SECRET_INSTRUCTIONS, chat.modelId(), List.of(kb, kb2))).andExpect(status().isOk());
        assertThat(detail(owner, id).get("draftIssues").get(0).get("code").asText()).isEqualTo("KB_EMBEDDING_MODELS_DIFFER");
        // whitespace-only instructions are no instructions
        edit(owner, id, config("Publisher", "   \n ", chat.modelId(), List.of(kb))).andExpect(status().isOk());
        assertThat(detail(owner, id).get("draftIssues").get(0).get("code").asText()).isEqualTo("INSTRUCTIONS_REQUIRED");

        // ready: publish (as the admin: both managers may)
        edit(owner, id, config("Publisher", SECRET_INSTRUCTIONS, chat.modelId(), List.of(kb))).andExpect(status().isOk());
        assertThat(detail(owner, id).get("draftIssues")).isEmpty();
        String before = etag(owner, id);
        send(post(ASSISTANTS + "/" + id + "/publish"), admin, null, null).andExpect(status().isPreconditionRequired());
        JsonNode published = read(send(post(ASSISTANTS + "/" + id + "/publish"), admin, before, null).andExpect(status().isOk()));
        assertThat(published.get("summary").get("status").asText()).isEqualTo("PUBLISHED");
        assertThat(published.get("summary").get("currentVersionNumber").asInt()).isEqualTo(1);
        assertThat(published.get("summary").get("hasDraft").asBoolean()).isFalse();
        assertThat(published.get("published").get("state").asText()).isEqualTo("PUBLISHED");
        assertThat(published.get("draft").isNull()).isTrue();
        send(post(ASSISTANTS + "/" + id + "/publish"), owner, before, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_VERSION_CONFLICT"));
        act(owner, id, "publish").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_NO_DRAFT"));

        // editing a published assistant creates draft 2; the live version stays as it was
        Map<String, Object> v2 = config("Publisher", SECRET_INSTRUCTIONS + " Version two.", chat.modelId(), List.of(kb));
        v2.put("retrievalLimit", 3);
        JsonNode editing = read(edit(owner, id, v2).andExpect(status().isOk()));
        assertThat(editing.get("draft").get("versionNumber").asInt()).isEqualTo(2);
        assertThat(editing.get("published").get("versionNumber").asInt()).isEqualTo(1);
        assertThat(editing.get("published").get("retrievalLimit").asInt()).as("live version untouched").isEqualTo(8);
        assertThat(editing.get("summary").get("hasDraft").asBoolean()).isTrue();
        act(owner, id, "publish").andExpect(status().isOk());
        JsonNode versions = read(getAs(owner, ASSISTANTS + "/" + id + "/versions").andExpect(status().isOk()));
        assertThat(versions).hasSize(2);
        assertThat(versions.get(0).get("versionNumber").asInt()).isEqualTo(2);
        assertThat(versions.get(0).get("state").asText()).isEqualTo("PUBLISHED");
        assertThat(versions.get(1).get("state").asText()).isEqualTo("SUPERSEDED");
        JsonNode old = read(getAs(owner, ASSISTANTS + "/" + id + "/versions/1").andExpect(status().isOk()));
        assertThat(old.get("instructions").asText()).as("history is kept as it was").isEqualTo(SECRET_INSTRUCTIONS);
        assertThat(old.get("retrievalLimit").asInt()).isEqualTo(8);
        getAs(owner, ASSISTANTS + "/" + id + "/versions/9").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ASSISTANT_VERSION_NOT_FOUND"));

        // copy an old version back into the draft: it becomes draft 3, the live version 2 stays until published
        send(post(ASSISTANTS + "/" + id + "/versions/1/copy-to-draft"), owner, null, null).andExpect(status().isPreconditionRequired());
        JsonNode copied = read(send(post(ASSISTANTS + "/" + id + "/versions/1/copy-to-draft"), owner, etag(owner, id), null).andExpect(status().isOk()));
        assertThat(copied.get("draft").get("versionNumber").asInt()).isEqualTo(3);
        assertThat(copied.get("draft").get("instructions").asText()).isEqualTo(SECRET_INSTRUCTIONS);
        assertThat(copied.get("draft").get("knowledgeBases").get(0).get("knowledgeBaseId").asText()).isEqualTo(kb);
        assertThat(copied.get("published").get("versionNumber").asInt()).isEqualTo(2);
        // copying again replaces the draft and reuses its number; the draft itself cannot be copied
        JsonNode again = read(send(post(ASSISTANTS + "/" + id + "/versions/2/copy-to-draft"), owner, etag(owner, id), null).andExpect(status().isOk()));
        assertThat(again.get("draft").get("versionNumber").asInt()).isEqualTo(3);
        assertThat(again.get("draft").get("retrievalLimit").asInt()).isEqualTo(3);
        send(post(ASSISTANTS + "/" + id + "/versions/3/copy-to-draft"), owner, etag(owner, id), null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_VERSION_IS_DRAFT"));
        send(post(ASSISTANTS + "/" + id + "/versions/9/copy-to-draft"), owner, etag(owner, id), null).andExpect(status().isNotFound());

        // the database refuses to change history even for the application's own role
        List<String> frozen = adminRows("SELECT version_id FROM assistant.assistant_versions WHERE tenant_id = '" + org.tenant()
                + "' AND state = 'SUPERSEDED'");
        assertThat(frozen).hasSize(1);
        try (Connection c = DriverManager.getConnection(DB.jdbcUrl(), DB.appRole(), DB.appPassword()); Statement st = c.createStatement()) {
            st.execute("SELECT set_config('sp3.tenant_id', '" + org.tenant() + "', false)");
            assertThatThrownBy(() -> st.execute(
                            "UPDATE assistant.assistant_versions SET instructions = 'changed' WHERE version_id = '" + frozen.get(0) + "'"))
                    .hasMessageContaining("cannot be changed");
        }

        // audit: ids, counts and field names only; never the instructions, names or messages
        List<String> log = audits(org.tenant(), "ASSISTANT_");
        assertThat(log).anyMatch(a -> a.startsWith("ASSISTANT_CREATED"));
        assertThat(log).anyMatch(a -> a.startsWith("ASSISTANT_PUBLISHED") && a.contains("\"versionNumber\": 2"));
        assertThat(log).anyMatch(a -> a.startsWith("ASSISTANT_UPDATED") && a.contains("instructions"));
        assertThat(String.join("\n", log)).doesNotContain(SECRET_INSTRUCTIONS).doesNotContain("Publisher").doesNotContain("Version two");
    }

    // ---- archive, restore ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("archive and restore: reversible, blocks edits and use, keeps the name, returns to the earlier state")
    void archiveAndRestore() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String member = tok(org.member1());
        Model chat = model(org.tenant(), true);
        String kb = kbWithModel(owner, model(org.tenant(), false));
        String live = publishedAssistant(owner, "Live one", chat, kb);
        String draftOnly = createAssistant(owner, "Draft only").get("summary").get("assistantId").asText();
        assertThat(available(member)).contains(live).doesNotContain(draftOnly);

        JsonNode archived = read(act(owner, live, "archive").andExpect(status().isOk()));
        assertThat(archived.get("summary").get("status").asText()).isEqualTo("ARCHIVED");
        assertThat(archived.get("summary").get("archivedAt").isNull()).isFalse();
        act(owner, live, "archive").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_ALREADY_ARCHIVED"));
        assertThat(available(member)).as("nobody can use an archived assistant").doesNotContain(live);
        assertThat(read(getAs(owner, ASSISTANTS).andExpect(status().isOk())).toString()).doesNotContain(live);
        assertThat(read(getAs(owner, ASSISTANTS + "?status=ARCHIVED").andExpect(status().isOk())).toString()).contains(live);
        edit(owner, live, config("Live one", "new text", chat.modelId(), List.of(kb))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_ARCHIVED"));
        act(owner, live, "publish").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_ARCHIVED"));
        setAccess(owner, live, "ALL", List.of()).andExpect(status().isConflict());
        send(post(ASSISTANTS + "/" + live + "/playground/search"), owner, null, Map.of("query", "alpha")).andExpect(status().isConflict());
        send(post(ASSISTANTS), owner, null, Map.of("name", "live ONE")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_NAME_CONFLICT"));

        act(owner, live, "restore").andExpect(status().isOk()).andExpect(jsonPath("$.summary.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.summary.archivedAt").doesNotExist());
        act(owner, live, "restore").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_NOT_ARCHIVED"));
        assertThat(available(member)).contains(live);

        act(owner, draftOnly, "archive").andExpect(status().isOk());
        act(owner, draftOnly, "restore").andExpect(status().isOk()).andExpect(jsonPath("$.summary.status").value("DRAFT"));
        assertThat(audits(org.tenant(), "ASSISTANT_ARCHIVED")).hasSize(2);
        assertThat(audits(org.tenant(), "ASSISTANT_RESTORED")).hasSize(2);
    }

    // ---- who may use an assistant -------------------------------------------------------------------------------------

    @Test
    @DisplayName("access: ALL, roles, departments; takes effect at once; managers get no special view; validation; department delete is protected")
    void accessPolicy() throws Exception {
        Org org = org();
        Org other = org();
        String owner = tok(org.owner());
        String admin = tok(org.admin());
        String m1 = tok(org.member1());
        String m2 = tok(org.member2());
        String reviewer = tok(org.reviewer());
        Model chat = model(org.tenant(), true);
        String kb = kbWithModel(owner, model(org.tenant(), false));
        String id = publishedAssistant(owner, "Shared", chat, kb);

        // the roles that can be named, with their ids; members may not read them
        JsonNode options = read(getAs(owner, ASSISTANTS + "/access-options").andExpect(status().isOk()));
        List<String> optionCodes = new ArrayList<>();
        options.forEach(o -> optionCodes.add(o.get("code").asText()));
        assertThat(optionCodes).contains("TENANT_OWNER", "TENANT_ADMIN", "TENANT_MEMBER", "TENANT_REVIEWER");
        assertThat(options.get(0).get("roleId").asText()).isNotBlank();
        getAs(m1, ASSISTANTS + "/access-options").andExpect(status().isForbidden());

        // open to everybody who may use assistants
        JsonNode open = read(getAs(owner, ASSISTANTS + "/" + id + "/access").andExpect(status().isOk()));
        assertThat(open.get("mode").asText()).isEqualTo("ALL");
        assertThat(open.get("principals")).isEmpty();
        for (String t : List.of(owner, admin, m1, m2, reviewer)) {
            assertThat(available(t)).contains(id);
        }
        JsonNode card = read(getAs(m1, ASSISTANTS + "/available").andExpect(status().isOk())).get(0);
        assertThat(card.toString()).as("users see no configuration").doesNotContain("instructions").doesNotContain(SECRET_INSTRUCTIONS).doesNotContain("model");
        assertThat(card.get("ready").asBoolean()).isTrue();

        // restricted to a role: only reviewers; owners and admins are not exempt (H-05)
        setAccess(owner, id, "RESTRICTED", List.of(role(roleId("TENANT_REVIEWER")))).andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("RESTRICTED")).andExpect(jsonPath("$.principals[0].type").value("ROLE"))
                .andExpect(jsonPath("$.principals[0].name").isNotEmpty());
        assertThat(available(reviewer)).contains(id);
        for (String t : List.of(owner, admin, m1, m2)) {
            assertThat(available(t)).as("not on the list").doesNotContain(id);
        }
        // restricted to a department: its members, at once when membership changes
        String dep = createDept(owner, "Support " + uniq());
        setMembers(owner, dep, org.member2()).andExpect(status().isOk());
        setAccess(owner, id, "RESTRICTED", List.of(dept(dep), role(roleId("TENANT_REVIEWER")))).andExpect(status().isOk()).andExpect(jsonPath("$.principals.length()").value(2));
        assertThat(available(m2)).contains(id);
        assertThat(available(m1)).doesNotContain(id);
        setMembers(owner, dep, org.member1()).andExpect(status().isOk());
        assertThat(available(m1)).as("membership counts at once").contains(id);
        assertThat(available(m2)).doesNotContain(id);

        // a department that decides who may use an assistant cannot be deleted
        String depEtag = etagOf(getAs(owner, DEPTS + "/" + dep).andExpect(status().isOk()));
        send(delete(DEPTS + "/" + dep), owner, depEtag, null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DEPARTMENT_IN_USE"));

        // back to everybody: the rows are gone
        setAccess(owner, id, "ALL", List.of()).andExpect(status().isOk()).andExpect(jsonPath("$.principals").isEmpty());
        assertThat(available(m2)).contains(id);
        assertThat(adminRows("SELECT count(*) FROM assistant.assistant_access WHERE tenant_id = '" + org.tenant() + "'").get(0)).isEqualTo("0");

        // validation
        setAccess(owner, id, "ALL", List.of(role(roleId("TENANT_REVIEWER")))).andExpect(status().isBadRequest());
        setAccess(owner, id, "RESTRICTED", List.of()).andExpect(status().isBadRequest());
        setAccess(owner, id, "SOMETIMES", List.of()).andExpect(status().isBadRequest());
        setAccess(owner, id, "RESTRICTED", List.of(Map.of("type", "USER", "id", org.member1().id().toString()))).andExpect(status().isBadRequest());
        setAccess(owner, id, "RESTRICTED", List.of(role(roleId("TENANT_REVIEWER")), role(roleId("TENANT_REVIEWER")))).andExpect(status().isBadRequest());
        setAccess(owner, id, "RESTRICTED", List.of(role(roleId("PLATFORM_ADMIN")))).andExpect(status().isBadRequest());
        setAccess(owner, id, "RESTRICTED", List.of(role(UUID.randomUUID().toString()))).andExpect(status().isBadRequest());
        setAccess(owner, id, "RESTRICTED", List.of(dept(UUID.randomUUID().toString()))).andExpect(status().isBadRequest());
        String foreignDept = createDept(tok(other.owner()), "Foreign " + uniq());
        setAccess(owner, id, "RESTRICTED", List.of(dept(foreignDept))).andExpect(status().isBadRequest());

        // If-Match, permissions
        send(put(ASSISTANTS + "/" + id + "/access"), owner, null, Map.of("mode", "ALL", "principals", List.of())).andExpect(status().isPreconditionRequired());
        String stale = etagOf(getAs(owner, ASSISTANTS + "/" + id + "/access").andExpect(status().isOk()));
        setAccess(owner, id, "ALL", List.of()).andExpect(status().isOk());
        send(put(ASSISTANTS + "/" + id + "/access"), owner, stale, Map.of("mode", "ALL", "principals", List.of())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_VERSION_CONFLICT"));
        getAs(m1, ASSISTANTS + "/" + id + "/access").andExpect(status().isForbidden());
        send(put(ASSISTANTS + "/" + id + "/access"), m1, stale, Map.of("mode", "ALL", "principals", List.of())).andExpect(status().isForbidden());

        // audit: counts only
        List<String> log = audits(org.tenant(), "ASSISTANT_ACCESS_CHANGED");
        assertThat(log).isNotEmpty();
        assertThat(log.get(0)).contains("\"mode\": \"RESTRICTED\"").contains("\"roles\": 1").doesNotContain(dep).doesNotContain("Support");
    }

    @Test
    @DisplayName("needs attention: a base archived or a model disabled after publishing is reported, never repaired silently")
    void needsAttention() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String member = tok(org.member1());
        Model chat = model(org.tenant(), true);
        String kb = kbWithModel(owner, model(org.tenant(), false));
        String id = publishedAssistant(owner, "Fragile", chat, kb);
        assertThat(detail(owner, id).get("publishedIssues")).isEmpty();

        send(post(KB_BASE + "/" + kb + "/archive"), owner, kbEtag(owner, kb), null).andExpect(status().isOk());
        JsonNode broken = detail(owner, id);
        assertThat(broken.get("publishedIssues").get(0).get("code").asText()).isEqualTo("KB_ARCHIVED");
        assertThat(broken.get("summary").get("needsAttention").asBoolean()).isTrue();
        assertThat(read(getAs(owner, ASSISTANTS).andExpect(status().isOk())).get("items").get(0).get("needsAttention").asBoolean()).isTrue();
        JsonNode card = read(getAs(member, ASSISTANTS + "/available").andExpect(status().isOk())).get(0);
        assertThat(card.get("ready").asBoolean()).isFalse();
        assertThat(broken.get("published").get("knowledgeBases").get(0).get("status").asText()).isEqualTo("ARCHIVED");

        send(post(KB_BASE + "/" + kb + "/restore"), owner, kbEtag(owner, kb), null).andExpect(status().isOk());
        assertThat(detail(owner, id).get("publishedIssues")).isEmpty();
        assertThat(read(getAs(member, ASSISTANTS + "/available").andExpect(status().isOk())).get(0).get("ready").asBoolean()).isTrue();

        admin("UPDATE ai_model.tenant_model_configs SET enabled = false WHERE config_id = '" + chat.configId() + "'");
        JsonNode noModel = detail(owner, id);
        assertThat(noModel.get("publishedIssues").get(0).get("code").asText()).isEqualTo("MODEL_UNAVAILABLE");
        assertThat(noModel.get("published").get("model").get("available").asBoolean()).isFalse();
        assertThat(read(getAs(member, ASSISTANTS + "/available").andExpect(status().isOk())).get(0).get("ready").asBoolean()).isFalse();
        // and a draft that still points at it cannot be published
        edit(owner, id, config("Fragile", SECRET_INSTRUCTIONS + " more", chat.modelId(), List.of(kb))).andExpect(status().isBadRequest());
    }

    // ---- tenant isolation ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("tenant isolation: another tenant's manager finds nothing and changes nothing; ids look unknown")
    void tenantIsolation() throws Exception {
        Org org = org();
        Org other = org();
        String owner = tok(org.owner());
        String intruder = tok(other.owner());
        Model chat = model(org.tenant(), true);
        String kb = kbWithModel(owner, model(org.tenant(), false));
        String id = publishedAssistant(owner, "Private", chat, kb);
        String etag = etag(owner, id);

        getAs(intruder, ASSISTANTS + "/" + id).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ASSISTANT_NOT_FOUND"));
        getAs(intruder, ASSISTANTS + "/" + UUID.randomUUID()).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ASSISTANT_NOT_FOUND"));
        getAs(intruder, ASSISTANTS + "/" + id + "/versions").andExpect(status().isNotFound());
        getAs(intruder, ASSISTANTS + "/" + id + "/versions/1").andExpect(status().isNotFound());
        getAs(intruder, ASSISTANTS + "/" + id + "/access").andExpect(status().isNotFound());
        send(put(ASSISTANTS + "/" + id), intruder, etag, config("Private", "x", chat.modelId(), List.of())).andExpect(status().isNotFound());
        send(post(ASSISTANTS + "/" + id + "/publish"), intruder, etag, null).andExpect(status().isNotFound());
        send(post(ASSISTANTS + "/" + id + "/archive"), intruder, etag, null).andExpect(status().isNotFound());
        send(post(ASSISTANTS + "/" + id + "/versions/1/copy-to-draft"), intruder, etag, null).andExpect(status().isNotFound());
        send(put(ASSISTANTS + "/" + id + "/access"), intruder, etag, Map.of("mode", "ALL", "principals", List.of())).andExpect(status().isNotFound());
        send(post(ASSISTANTS + "/" + id + "/playground/search"), intruder, null, Map.of("query", "alpha")).andExpect(status().isNotFound());
        assertThat(read(getAs(intruder, ASSISTANTS).andExpect(status().isOk())).get("totalElements").asLong()).isZero();
        assertThat(available(tok(other.member1()))).isEmpty();
        assertThat(detail(owner, id).get("summary").get("status").asText()).as("nothing changed").isEqualTo("PUBLISHED");
        // the same name is free in another tenant
        createAssistant(intruder, "Private");
    }

    // ---- playground ---------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("playground: retrieval preview with the settings of the draft or the live version, document access applies, no question in audit")
    void playground() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String member = tok(org.member1());
        Model chat = model(org.tenant(), true);
        Model embed = model(org.tenant(), false);
        String kb = createKb(owner, "Playground");
        String open = upload(owner, kb, alpha()).get("documentId").asText();
        String secret = upload(owner, kb, alpha()).get("documentId").asText();
        String docEtag = etagOf(getAs(owner, "/api/v1/documents/" + secret + "/access").andExpect(status().isOk()));
        send(put("/api/v1/documents/" + secret + "/access"), owner, docEtag,
                Map.of("mode", "RESTRICTED", "principals", List.of(Map.of("type", "USER", "id", org.member1().id().toString())))).andExpect(status().isOk());
        processAll();
        send(put(KB_BASE + "/" + kb + "/embedding-model"), owner, kbEtag(owner, kb), Map.of("modelId", embed.modelId())).andExpect(status().isOk());
        indexAll();
        String id = createAssistant(owner, "Tryout").get("summary").get("assistantId").asText();
        String question = "alpha unmistakable-question-" + uniq();
        String path = ASSISTANTS + "/" + id + "/playground/search";

        // nothing configured yet
        send(post(path), owner, null, Map.of("query", question)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_HAS_NO_KNOWLEDGE_BASES"));
        send(post(path), owner, null, Map.of("query", question, "source", "PUBLISHED")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_NOT_PUBLISHED"));
        send(post(path), owner, null, Map.of("query", question, "source", "SOMETIMES")).andExpect(status().isBadRequest());
        send(post(path), member, null, Map.of("query", question)).andExpect(status().isForbidden());
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());

        // the draft's knowledge base is searched; the owner is on no list, so the restricted document stays hidden
        Map<String, Object> cfg = config("Tryout", SECRET_INSTRUCTIONS, chat.modelId(), List.of(kb));
        edit(owner, id, cfg).andExpect(status().isOk());
        JsonNode found = read(send(post(path), owner, null, Map.of("query", question)).andExpect(status().isOk()).andExpect(jsonPath("$.sufficient").value(true)));
        assertThat(found.get("versionNumber").asInt()).isEqualTo(1);
        assertThat(found.get("state").asText()).isEqualTo("DRAFT");
        assertThat(found.get("results")).hasSize(1);
        assertThat(found.get("results").get(0).get("source").get("documentId").asText()).isEqualTo(open);
        assertThat(gateway.questions).anyMatch(q -> q.contains("unmistakable"));
        assertThat(found.toString()).doesNotContain("objectKey").doesNotContain(SECRET_INSTRUCTIONS);

        // the version's settings apply: retrieval limit, minimum similarity, abstain message
        Map<String, Object> strict = new LinkedHashMap<>(cfg);
        strict.put("retrievalLimit", 1);
        strict.put("minSimilarity", 0.9);
        strict.put("abstainMessage", "Nothing found, ask a colleague.");
        edit(owner, id, strict).andExpect(status().isOk());
        JsonNode miss = read(send(post(path), owner, null, Map.of("query", "beta something else entirely")).andExpect(status().isOk()));
        assertThat(miss.get("sufficient").asBoolean()).as("best score is below the version's minimum").isFalse();
        assertThat(miss.get("abstainMessage").asText()).isEqualTo("Nothing found, ask a colleague.");
        assertThat(miss.get("results").size()).as("the limit of the version").isLessThanOrEqualTo(1);
        assertThat(read(send(post(path), owner, null, Map.of("query", question)).andExpect(status().isOk())).get("sufficient").asBoolean()).isTrue();

        // live version versus draft
        act(owner, id, "publish").andExpect(status().isOk());
        send(post(path), owner, null, Map.of("query", question, "source", "DRAFT")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_NO_DRAFT"));
        JsonNode live = read(send(post(path), owner, null, Map.of("query", question, "source", "PUBLISHED")).andExpect(status().isOk()));
        assertThat(live.get("state").asText()).isEqualTo("PUBLISHED");
        assertThat(read(send(post(path), owner, null, Map.of("query", question)).andExpect(status().isOk())).get("state").asText())
                .as("without a draft the live version is used").isEqualTo("PUBLISHED");

        // validation and provider failures are the retrieval errors of EPIC-07
        send(post(path), owner, null, Map.of("query", "   ")).andExpect(status().isBadRequest());
        gateway.failWith.set(com.sp3.foundry.platform.aimodel.gateway.GatewayErrorCode.PROVIDER_ERROR);
        send(post(path), owner, null, Map.of("query", question)).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("EMBEDDING_UNAVAILABLE"));
        gateway.reset();

        // audit: version, counts and verdict; never the question
        List<String> log = audits(org.tenant(), "ASSISTANT_PLAYGROUND_USED");
        assertThat(log).isNotEmpty();
        assertThat(String.join("\n", log)).contains("\"sufficient\"").doesNotContain("unmistakable").doesNotContain(question);
    }
}
