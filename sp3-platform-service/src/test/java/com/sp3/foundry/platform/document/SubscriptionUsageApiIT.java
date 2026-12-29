package com.sp3.foundry.platform.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
import com.sp3.foundry.platform.aimodel.gateway.Usage;
import com.sp3.foundry.platform.identity.password.PasswordService;
import com.sp3.foundry.platform.testsupport.TestDatabase;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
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
 * End-to-end tests of EPIC-10 against a real PostgreSQL with pgvector: plans and subscriptions (platform side), the tenant's own view,
 * resource limits (users, knowledge bases, assistants, documents, storage), what each model request records (tokens, cost estimate,
 * failures, refusals), the monthly token allowance, the per-user rate limit, a suspended subscription, usage reports and who may read
 * them, tenant isolation and a race at the limit.
 *
 * <p>The embedding provider and the chat model are TEST-ONLY fakes (one-hot embeddings, a scripted chat model reporting 120 input and
 * 30 output tokens, 10 embedding tokens per text). They prove the platform's own counting, limits and wiring, not the numbers a real
 * provider would report. Workers are switched off; the tests call the processor and the indexer directly. Storage is in memory.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({SubscriptionUsageApiIT.TestParts.class})
class SubscriptionUsageApiIT {

    private static final TestDatabase DB = TestDatabase.create();
    private static final KeyPair KEY = generateKey();
    private static final String PASSWORD = "Correct-horse-battery-1";
    private static final String ASSISTANTS = "/api/v1/assistants";
    private static final String KB_BASE = "/api/v1/knowledge-bases";
    private static final int DIMS = 1024;
    private static final String SECRET_INSTRUCTIONS = "Answer politely and never mention the secret-word-" + UUID.randomUUID();
    private static final String GOOD_REPLY = "{\"answer\":\"The answer is 42.\",\"status\":\"GROUNDED\",\"passages\":[1]}";
    private static final String HELLO = "What does alpha mean?";

    /** TEST-ONLY gateway: one-hot embeddings, a scripted chat model, and switches to make either fail. */
    static final class ChatGateway implements ModelGateway {
        final AtomicReference<GatewayErrorCode> embedFailure = new AtomicReference<>();
        final AtomicReference<GatewayErrorCode> chatFailure = new AtomicReference<>();
        final AtomicReference<Function<ChatRequest, String>> script = new AtomicReference<>(r -> GOOD_REPLY);
        final List<ChatRequest> chats = Collections.synchronizedList(new ArrayList<>());
        final List<String> questions = Collections.synchronizedList(new ArrayList<>());

        @Override
        public ChatResult chat(GatewayTarget target, ChatRequest request) {
            GatewayErrorCode failure = chatFailure.get();
            if (failure != null) {
                throw new GatewayException(failure);
            }
            chats.add(request);
            return new ChatResult(script.get().apply(request), new Usage(120, 30), target.settings().providerCode(), target.modelCode(), 5);
        }

        @Override
        public EmbeddingResult embed(GatewayTarget target, EmbeddingRequest request) {
            GatewayErrorCode failure = embedFailure.get();
            if (failure != null) {
                throw new GatewayException(failure);
            }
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
            embedFailure.set(null);
            chatFailure.set(null);
            script.set(r -> GOOD_REPLY);
            chats.clear();
            questions.clear();
        }

        String systemPrompt(int call) {
            return chats.get(call).messages().get(0).content();
        }
    }

    @TestConfiguration
    static class TestParts {
        @Bean @Primary AccessAndRetrievalApiIT.MemoryStorage memoryStorage() { return new AccessAndRetrievalApiIT.MemoryStorage(); }

        @Bean @Primary ChatGateway chatGateway() { return new ChatGateway(); }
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
    @Autowired ChatGateway gateway;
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


    private ResultActions uploadRaw(String token, String kb, String text) throws Exception {
        return mvc.perform(multipart(KB_BASE + "/" + kb + "/documents")
                .file(new MockMultipartFile("file", "doc-" + uniq() + ".txt", "text/plain", text.getBytes(StandardCharsets.UTF_8)))
                .header("Authorization", "Bearer " + token));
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

    private ResultActions ask(String token, String assistant, String conversation, String question) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("conversationId", conversation);
        body.put("question", question);
        return send(post(ASSISTANTS + "/" + assistant + "/chat"), token, null, body);
    }

    private JsonNode askOk(String token, String assistant, String conversation, String question) throws Exception {
        return read(ask(token, assistant, conversation, question).andExpect(status().isOk()));
    }


    // ---- helpers of this test class -----------------------------------------------------------------------------------

    private static final String PLANS = "/api/v1/platform/plans";

    record Fx(Org org, String owner, String admin, String member, String member2, Model chat, Model embedding, String kb, String assistant) {}

    private Fx fixture() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        Model embedding = model(org.tenant(), false);
        Model chat = model(org.tenant(), true);
        String kb = kbWithModel(owner, embedding);
        upload(owner, kb, alpha());
        processAll();
        indexAll();
        String assistant = publishedAssistant(owner, "Helper", chat, kb);
        return new Fx(org, owner, tok(org.admin()), tok(org.member1()), tok(org.member2()), chat, embedding, kb, assistant);
    }

    private String platformToken() throws Exception {
        return tok(platformAdmin());
    }

    private String subscriptionPath(UUID tenant) {
        return "/api/v1/platform/tenants/" + tenant + "/subscription";
    }

    private UUID defaultPlanId() {
        return jdbc.queryForObject("SELECT plan_id FROM platform.subscription_plans WHERE code = 'DEFAULT'", UUID.class);
    }

    /** Puts the tenant on the plan (DEFAULT when planId is null) with the given status and limit overrides. */
    private JsonNode subscribe(String platformToken, UUID tenant, UUID planId, String status, Map<String, Object> overrides) throws Exception {
        ResultActions current = getAs(platformToken, subscriptionPath(tenant)).andExpect(status().isOk());
        String etag = etagOf(current);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("planId", planId == null ? defaultPlanId() : planId);
        body.put("status", status);
        body.put("limitOverrides", overrides);
        return read(send(put(subscriptionPath(tenant)), platformToken, etag, body).andExpect(status().isOk()));
    }

    private JsonNode createPlan(String platformToken, String code, Map<String, Object> limits) throws Exception {
        return read(send(post(PLANS), platformToken, null, Map.of("code", code, "name", "Plan " + code, "limits", limits)).andExpect(status().isCreated()));
    }

    private static String planCode() {
        return "PLAN_" + uniq().toUpperCase();
    }

    private ResultActions invite(String token, String role) throws Exception {
        return send(post("/api/v1/users"), token, null,
                Map.of("email", "invited-" + uniq() + "@example.test", "displayName", "Invited", "roles", List.of(role)));
    }

    private ResultActions createKbRaw(String token) throws Exception {
        return send(post(KB_BASE), token, null, Map.of("name", "Extra " + uniq()));
    }

    private ResultActions createAssistantRaw(String token) throws Exception {
        return send(post(ASSISTANTS), token, null, Map.of("name", "Extra " + uniq(), "description", "d"));
    }

    private void price(Model model, String input, String output) throws Exception {
        admin("UPDATE ai_model.model_catalog SET input_price_per_million = " + input + ", output_price_per_million = " + output
                + ", price_currency = 'USD', price_as_of = current_date WHERE model_id = '" + model.modelId() + "'");
    }

    private List<String> usageRows(UUID tenant, String kind) throws Exception {
        return adminRows("SELECT status || '/' || coalesce(error_code, '-') || '/' || input_tokens || '/' || output_tokens || '/' || tokens_reported || '/' || cost_known "
                + "FROM usage.usage_records WHERE tenant_id = '" + tenant + "' AND kind = '" + kind + "' ORDER BY occurred_at, usage_id");
    }

    private static BigDecimal amount(JsonNode money, String currency) {
        for (JsonNode m : money) {
            if (currency.equals(m.get("currency").asText())) {
                return m.get("amount").decimalValue();
            }
        }
        return null;
    }

    private JsonNode meter(JsonNode view, String key) {
        for (JsonNode m : view.get("limits")) {
            if (key.equals(m.get("key").asText())) {
                return m;
            }
        }
        throw new AssertionError("no meter " + key);
    }

    // ---- plans (platform side) ----------------------------------------------------------------------------------------

    @Test
    @DisplayName("plans: created and changed by platform administrators only, limits checked, If-Match enforced, DEFAULT protected, audit holds codes and numbers only")
    void plans() throws Exception {
        String pt = platformToken();
        Org o = org();
        String owner = tok(o.owner());
        String code = planCode();
        Map<String, Object> limits = Map.of("max_users", 10, "monthly_input_tokens", 1000000, "overage_policy", "ALLOW");
        ResultActions created = send(post(PLANS), pt, null, Map.of("code", code, "name", "Test plan", "description", "For tests", "limits", limits))
                .andExpect(status().isCreated());
        JsonNode plan = read(created);
        String id = plan.get("id").asText();
        assertThat(etagOf(created)).isEqualTo("\"0\"");
        assertThat(plan.get("limits").get("max_users").asInt()).isEqualTo(10);
        assertThat(plan.get("limits").get("overage_policy").asText()).isEqualTo("ALLOW");
        assertThat(plan.get("subscribers").asInt()).isZero();
        assertThat(plan.get("status").asText()).isEqualTo("ACTIVE");

        send(post(PLANS), pt, null, Map.of("code", code, "name", "Again", "limits", Map.of())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PLAN_CODE_EXISTS"));
        for (Map<String, Object> bad : List.<Map<String, Object>>of(Map.of("max_user", 1), Map.of("max_users", -1), Map.of("max_users", 1.5),
                Map.of("max_users", "ten"), Map.of("overage_policy", "MAYBE"), Map.of("max_users", 1234567890123456L))) {
            send(post(PLANS), pt, null, Map.of("code", planCode(), "name", "Bad", "limits", bad)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        send(post(PLANS), pt, null, Map.of("code", "lower", "name", "Bad", "limits", Map.of())).andExpect(status().isBadRequest());
        send(post(PLANS), pt, null, Map.of("code", planCode(), "name", "  ", "limits", Map.of())).andExpect(status().isBadRequest());

        ResultActions fetched = getAs(pt, PLANS + "/" + id).andExpect(status().isOk());
        String etag = etagOf(fetched);
        send(put(PLANS + "/" + id), pt, null, Map.of("name", "Renamed")).andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.code").value("IF_MATCH_REQUIRED"));
        ResultActions renamed = send(put(PLANS + "/" + id), pt, etag, Map.of("name", "Renamed", "limits", Map.of("max_users", 20)))
                .andExpect(status().isOk());
        JsonNode after = read(renamed);
        assertThat(after.get("name").asText()).isEqualTo("Renamed");
        assertThat(after.get("limits").has("monthly_input_tokens")).as("limits replace the whole object").isFalse();
        assertThat(after.get("limits").get("max_users").asInt()).isEqualTo(20);
        assertThat(etagOf(renamed)).isEqualTo("\"1\"");
        send(put(PLANS + "/" + id), pt, etag, Map.of("name", "Stale")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_VERSION_CONFLICT"));

        String defaultEtag = etagOf(getAs(pt, PLANS + "/" + defaultPlanId()).andExpect(status().isOk()));
        send(put(PLANS + "/" + defaultPlanId()), pt, defaultEtag, Map.of("status", "RETIRED")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DEFAULT_PLAN_PROTECTED"));
        JsonNode list = read(getAs(pt, PLANS).andExpect(status().isOk()));
        assertThat(list.get(0).get("code").asText()).isEqualTo("DEFAULT");
        assertThat(list.get(0).get("limits").get("max_documents").asInt()).isEqualTo(1000);

        // only platform administrators with the permission
        getAs(owner, PLANS).andExpect(status().isForbidden());
        send(post(PLANS), owner, null, Map.of("code", planCode(), "name", "Evil", "limits", Map.of())).andExpect(status().isForbidden());
        mvc.perform(get(PLANS)).andExpect(status().isUnauthorized());

        List<String> audit = adminRows("SELECT details_json::text FROM governance.audit_logs WHERE action = 'PLAN_CREATED' AND resource_id = '" + id + "'");
        assertThat(audit).hasSize(1);
        assertThat(audit.get(0)).contains(code).contains("max_users").doesNotContain("For tests");
        assertThat(adminRows("SELECT action FROM governance.audit_logs WHERE action = 'PLAN_UPDATED' AND resource_id = '" + id + "'")).hasSize(1);
    }

    @Test
    @DisplayName("a plan with tenants on it cannot be retired; a retired plan cannot be given to a tenant")
    void retiring() throws Exception {
        String pt = platformToken();
        Org o = org();
        JsonNode plan = createPlan(pt, planCode(), Map.of("max_users", 100));
        String id = plan.get("id").asText();
        subscribe(pt, o.tenant(), UUID.fromString(id), "ACTIVE", Map.of());
        String etag = etagOf(getAs(pt, PLANS + "/" + id).andExpect(status().isOk()));
        send(put(PLANS + "/" + id), pt, etag, Map.of("status", "RETIRED")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PLAN_IN_USE"));
        assertThat(read(getAs(pt, PLANS + "/" + id)).get("subscribers").asInt()).isEqualTo(1);

        JsonNode spare = createPlan(pt, planCode(), Map.of());
        String spareId = spare.get("id").asText();
        String spareEtag = etagOf(getAs(pt, PLANS + "/" + spareId).andExpect(status().isOk()));
        send(put(PLANS + "/" + spareId), pt, spareEtag, Map.of("status", "RETIRED")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RETIRED"));
        send(put(subscriptionPath(o.tenant())), pt, etagOf(getAs(pt, subscriptionPath(o.tenant()))), Map.of("planId", spareId))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PLAN_RETIRED"));
        assertThat(read(getAs(pt, PLANS + "?status=ACTIVE")).findValuesAsText("id")).doesNotContain(spareId);
        assertThat(adminRows("SELECT action FROM governance.audit_logs WHERE action = 'PLAN_RETIRED' AND resource_id = '" + spareId + "'")).hasSize(1);
    }

    // ---- subscriptions ------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("assigning a plan: fallback to DEFAULT before, If-Match afterwards, validation, closed tenants, audit; the tenant sees plan and limits")
    void subscriptions() throws Exception {
        String pt = platformToken();
        Org o = org();
        String owner = tok(o.owner());
        String member = tok(o.member1());

        JsonNode before = read(getAs(owner, "/api/v1/subscription").andExpect(status().isOk()));
        assertThat(before.get("plan").get("code").asText()).isEqualTo("DEFAULT");
        assertThat(before.get("fallback").asBoolean()).isTrue();
        assertThat(before.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(meter(before, "max_documents").get("limit").asLong()).isEqualTo(1000);
        assertThat(meter(before, "max_users").get("used").asLong()).isEqualTo(5);
        assertThat(meter(before, "max_users").get("level").asText()).isEqualTo("NONE");
        assertThat(meter(before, "requests_per_minute_per_user").get("used").isNull()).isTrue();
        getAs(member, "/api/v1/subscription").andExpect(status().isForbidden());
        JsonNode viaPlatform = read(getAs(pt, subscriptionPath(o.tenant())).andExpect(status().isOk()));
        assertThat(viaPlatform.get("fallback").asBoolean()).isTrue();

        String planCode = planCode();
        String planId = createPlan(pt, planCode, Map.of("max_users", 40, "max_knowledge_bases", 3)).get("id").asText();
        Map<String, Object> first = Map.of("planId", planId, "status", "TRIAL", "limitOverrides", Map.of("max_users", 50));
        ResultActions assigned = send(put(subscriptionPath(o.tenant())), pt, null, first).andExpect(status().isOk());
        assertThat(etagOf(assigned)).isEqualTo("\"0\"");
        assertThat(read(assigned).get("fallback").asBoolean()).isFalse();

        send(put(subscriptionPath(o.tenant())), pt, null, first).andExpect(status().isPreconditionRequired());
        send(put(subscriptionPath(o.tenant())), pt, "\"99\"", first).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_VERSION_CONFLICT"));
        send(put(subscriptionPath(o.tenant())), pt, "\"0\"", Map.of("planId", planId, "status", "ACTIVE", "limitOverrides", Map.of("max_users", 60)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.effectiveLimits.max_users").value(60))
                .andExpect(jsonPath("$.planLimits.max_users").value(40));

        JsonNode view = read(getAs(owner, "/api/v1/subscription").andExpect(status().isOk()));
        assertThat(view.get("plan").get("code").asText()).isEqualTo(planCode);
        assertThat(view.get("fallback").asBoolean()).isFalse();
        assertThat(meter(view, "max_users").get("limit").asLong()).isEqualTo(60);
        assertThat(meter(view, "max_users").get("overridden").asBoolean()).isTrue();
        assertThat(meter(view, "max_knowledge_bases").get("limit").asLong()).isEqualTo(3);
        assertThat(meter(view, "max_knowledge_bases").get("overridden").asBoolean()).isFalse();

        String etag = etagOf(getAs(pt, subscriptionPath(o.tenant())));
        send(put(subscriptionPath(o.tenant())), pt, etag, Map.of("status", "ACTIVE")).andExpect(status().isBadRequest());
        send(put(subscriptionPath(o.tenant())), pt, etag, Map.of("planId", UUID.randomUUID().toString())).andExpect(status().isBadRequest());
        send(put(subscriptionPath(o.tenant())), pt, etag, Map.of("planId", planId, "status", "ENDED")).andExpect(status().isBadRequest());
        send(put(subscriptionPath(o.tenant())), pt, etag, Map.of("planId", planId, "limitOverrides", Map.of("nope", 1))).andExpect(status().isBadRequest());
        send(put(subscriptionPath(UUID.randomUUID())), pt, null, Map.of("planId", planId)).andExpect(status().isNotFound());
        // a tenant never changes its own plan or limits, and platform endpoints are closed to tenant tokens
        send(put(subscriptionPath(o.tenant())), owner, etag, Map.of("planId", planId, "limitOverrides", Map.of("max_users", 999999))).andExpect(status().isForbidden());
        assertThat(adminRows("SELECT limit_overrides_json::text FROM platform.subscriptions WHERE tenant_id = '" + o.tenant() + "'").get(0)).contains("60");

        admin("UPDATE platform.tenants SET status = 'CLOSED' WHERE tenant_id = '" + o.tenant() + "'");
        send(put(subscriptionPath(o.tenant())), pt, etag, Map.of("planId", planId)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TENANT_CLOSED"));

        List<String> audit = adminRows("SELECT action || ' ' || details_json::text FROM governance.audit_logs WHERE tenant_id = '" + o.tenant()
                + "' AND action LIKE 'SUBSCRIPTION_%' ORDER BY created_at");
        assertThat(audit).hasSize(2);
        assertThat(audit.get(0)).startsWith("SUBSCRIPTION_ASSIGNED").contains(planCode).contains("max_users");
        assertThat(audit.get(1)).startsWith("SUBSCRIPTION_CHANGED").contains("TRIAL").contains("50 -> 60");
    }

    // ---- resource limits ----------------------------------------------------------------------------------------------

    @Test
    @DisplayName("users: invitations stop at the plan's limit, deactivating frees a seat, a deactivated user needs a seat to come back")
    void userSeats() throws Exception {
        String pt = platformToken();
        Org o = org();
        String owner = tok(o.owner());
        subscribe(pt, o.tenant(), null, "ACTIVE", Map.of("max_users", 5));
        invite(owner, "TENANT_MEMBER").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("USER_LIMIT_REACHED"))
                .andExpect(jsonPath("$.details[0].message").value("max_users"));
        subscribe(pt, o.tenant(), null, "ACTIVE", Map.of("max_users", 6));
        invite(owner, "TENANT_MEMBER").andExpect(status().isCreated());
        invite(owner, "TENANT_MEMBER").andExpect(status().isConflict());
        send(patch("/api/v1/users/" + o.member2().id()), owner, null, Map.of("status", "DEACTIVATED")).andExpect(status().isOk());
        invite(owner, "TENANT_MEMBER").andExpect(status().isCreated());
        send(patch("/api/v1/users/" + o.member2().id()), owner, null, Map.of("status", "ACTIVE")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_LIMIT_REACHED"));
        subscribe(pt, o.tenant(), null, "ACTIVE", Map.of("max_users", 7));
        send(patch("/api/v1/users/" + o.member2().id()), owner, null, Map.of("status", "ACTIVE")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("knowledge bases, assistants, documents and stored bytes: hard limits from the plan, with the existing error codes")
    void resourceLimits() throws Exception {
        String pt = platformToken();
        Fx f = fixture();
        UUID tenant = f.org().tenant();

        subscribe(pt, tenant, null, "ACTIVE", Map.of("max_knowledge_bases", 1, "max_assistants", 1, "max_documents", 1));
        createKbRaw(f.owner()).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KB_LIMIT_REACHED"));
        createAssistantRaw(f.owner()).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ASSISTANT_LIMIT_REACHED"));
        uploadRaw(f.owner(), f.kb(), alpha()).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_QUOTA_EXCEEDED"));

        subscribe(pt, tenant, null, "ACTIVE", Map.of("max_knowledge_bases", 2, "max_assistants", 2, "max_documents", 2, "max_storage_bytes", 1));
        createKbRaw(f.owner()).andExpect(status().isCreated());
        createAssistantRaw(f.owner()).andExpect(status().isCreated());
        uploadRaw(f.owner(), f.kb(), alpha()).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_QUOTA_EXCEEDED"));
        subscribe(pt, tenant, null, "ACTIVE", Map.of("max_knowledge_bases", 2, "max_assistants", 2, "max_documents", 2));
        uploadRaw(f.owner(), f.kb(), alpha()).andExpect(status().isCreated());
        uploadRaw(f.owner(), f.kb(), alpha()).andExpect(status().isConflict());

        JsonNode view = read(getAs(f.owner(), "/api/v1/subscription").andExpect(status().isOk()));
        assertThat(meter(view, "max_documents").get("used").asLong()).isEqualTo(2);
        assertThat(meter(view, "max_documents").get("level").asText()).isEqualTo("REACHED");
        assertThat(meter(view, "max_documents").get("percent").asInt()).isEqualTo(100);
        assertThat(meter(view, "max_knowledge_bases").get("level").asText()).isEqualTo("REACHED");
        assertThat(meter(view, "max_storage_bytes").get("limit").asLong()).as("no plan limit: the platform ceiling shows").isEqualTo(5L * 1024 * 1024 * 1024);
    }

    @Test
    @DisplayName("a race at the limit: parallel knowledge base creations never go past it")
    void raceAtTheLimit() throws Exception {
        String pt = platformToken();
        Org o = org();
        String owner = tok(o.owner());
        subscribe(pt, o.tenant(), null, "ACTIVE", Map.of("max_knowledge_bases", 1));
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                results.add(pool.submit(() -> createKbRaw(owner).andReturn().getResponse().getStatus()));
            }
            int created = 0;
            int refused = 0;
            for (Future<Integer> r : results) {
                int code = r.get();
                if (code == 201) {
                    created++;
                } else if (code == 409) {
                    refused++;
                }
            }
            assertThat(created).isEqualTo(1);
            assertThat(refused).isEqualTo(3);
        } finally {
            pool.shutdown();
        }
        assertThat(adminRows("SELECT count(*) FROM knowledge.knowledge_bases WHERE tenant_id = '" + o.tenant() + "'").get(0)).isEqualTo("1");
    }

    // ---- what each request records ------------------------------------------------------------------------------------

    @Test
    @DisplayName("a question records its chat and embedding usage with tokens and an estimated cost; unknown prices stay unknown; reports add it up")
    void usageIsRecorded() throws Exception {
        String pt = platformToken();
        Fx f = fixture();
        UUID tenant = f.org().tenant();
        assertThat(usageRows(tenant, "EMBEDDING_INDEX")).as("indexing the document was recorded").isNotEmpty()
                .allMatch(r -> r.startsWith("SUCCESS/-/") && r.endsWith("/true/false"));

        askOk(f.member(), f.assistant(), null, HELLO);
        assertThat(usageRows(tenant, "CHAT")).containsExactly("SUCCESS/-/120/30/true/false");
        assertThat(usageRows(tenant, "EMBEDDING_QUERY")).containsExactly("SUCCESS/-/10/0/true/false");
        JsonNode unpriced = read(getAs(f.owner(), "/api/v1/usage/summary").andExpect(status().isOk()));
        assertThat(unpriced.get("totals").get("estimatedCost")).as("no price: no sum, not zero").isEmpty();
        assertThat(unpriced.get("totals").get("unknownCostRequests").asLong()).isGreaterThanOrEqualTo(2);

        price(f.chat(), "1.0", "2.0");
        price(f.embedding(), "0.5", "NULL");
        askOk(f.member(), f.assistant(), null, HELLO);
        assertThat(adminRows("SELECT estimated_cost::text || ' ' || cost_currency FROM usage.usage_records WHERE tenant_id = '" + tenant
                + "' AND kind = 'CHAT' AND cost_known")).containsExactly("0.00018000 USD");
        assertThat(adminRows("SELECT estimated_cost::text FROM usage.usage_records WHERE tenant_id = '" + tenant
                + "' AND kind = 'EMBEDDING_QUERY' AND cost_known")).containsExactly("0.00000500");

        JsonNode byKind = read(getAs(f.owner(), "/api/v1/usage/breakdown?by=kind").andExpect(status().isOk()));
        JsonNode chat = null;
        for (JsonNode row : byKind.get("rows")) {
            if ("CHAT".equals(row.get("key").asText())) {
                chat = row.get("totals");
            }
        }
        assertThat(chat).isNotNull();
        assertThat(chat.get("requests").asLong()).isEqualTo(2);
        assertThat(chat.get("inputTokens").asLong()).isEqualTo(240);
        assertThat(chat.get("outputTokens").asLong()).isEqualTo(60);
        assertThat(chat.get("unknownCostRequests").asLong()).isEqualTo(1);
        assertThat(amount(chat.get("estimatedCost"), "USD")).isEqualByComparingTo("0.00018");
        assertThat(byKind.get("note").asText()).contains("estimates");

        JsonNode byAssistant = read(getAs(f.owner(), "/api/v1/usage/breakdown?by=assistant").andExpect(status().isOk()));
        boolean found = false;
        for (JsonNode row : byAssistant.get("rows")) {
            if (f.assistant().equals(row.get("key").asText())) {
                found = true;
                assertThat(row.get("label").asText()).isEqualTo("Helper");
                assertThat(row.get("totals").get("requests").asLong()).isEqualTo(4);
            }
        }
        assertThat(found).isTrue();
        JsonNode byUser = read(getAs(f.owner(), "/api/v1/usage/breakdown?by=user").andExpect(status().isOk()));
        assertThat(byUser.toString()).doesNotContain("@example.test");
        getAs(f.owner(), "/api/v1/usage/breakdown?by=tenant").andExpect(status().isBadRequest());
        getAs(f.owner(), "/api/v1/usage/summary?from=2026-01-02&to=2026-01-01").andExpect(status().isBadRequest());
        getAs(f.owner(), "/api/v1/usage/summary?from=2024-01-01&to=2026-01-01").andExpect(status().isBadRequest());

        // who may read what
        getAs(f.member(), "/api/v1/usage/summary").andExpect(status().isForbidden());
        getAs(f.member(), "/api/v1/usage/breakdown").andExpect(status().isForbidden());
        JsonNode mine = read(getAs(f.member(), "/api/v1/usage/me").andExpect(status().isOk()));
        assertThat(mine.get("totals").get("requests").asLong()).isEqualTo(4);
        JsonNode theirs = read(getAs(f.member2(), "/api/v1/usage/me").andExpect(status().isOk()));
        assertThat(theirs.get("totals").get("requests").asLong()).isZero();
        getAs(pt, "/api/v1/usage/summary").andExpect(status().isForbidden());

        // the subscription view counts the tokens this month
        JsonNode view = read(getAs(f.owner(), "/api/v1/subscription").andExpect(status().isOk()));
        assertThat(meter(view, "monthly_input_tokens").get("used").asLong()).isEqualTo(240);
        assertThat(meter(view, "monthly_output_tokens").get("used").asLong()).isEqualTo(60);
        assertThat(meter(view, "monthly_embedding_tokens").get("used").asLong()).isGreaterThan(20);

        // nothing but ids, counts and codes is stored or logged
        assertThat(adminRows("SELECT count(*) FROM usage.usage_records WHERE tenant_id = '" + tenant + "' AND (trace_id ILIKE '%alpha%' OR model_code ILIKE '%alpha%')").get(0)).isEqualTo("0");
        assertThat(adminRows("SELECT details_json::text FROM governance.audit_logs WHERE tenant_id = '" + tenant + "' AND action = 'CHAT_ANSWERED' LIMIT 1").get(0))
                .doesNotContain(HELLO);
    }

    @Test
    @DisplayName("a failed model call is recorded as FAILED with its code and no tokens; the answer still reports the failure safely")
    void failuresAreRecorded() throws Exception {
        Fx f = fixture();
        gateway.chatFailure.set(GatewayErrorCode.TIMEOUT);
        JsonNode answer = askOk(f.member(), f.assistant(), null, HELLO);
        assertThat(answer.get("answerStatus").asText()).isEqualTo("ERROR");
        assertThat(usageRows(f.org().tenant(), "CHAT")).containsExactly("FAILED/TIMEOUT/0/0/false/false");
        gateway.reset();
        gateway.embedFailure.set(GatewayErrorCode.PROVIDER_UNAVAILABLE);
        askOk(f.member(), f.assistant(), null, HELLO);
        // the first question's embedding worked; only the second one failed
        assertThat(usageRows(f.org().tenant(), "EMBEDDING_QUERY")).containsExactly("SUCCESS/-/10/0/true/false", "FAILED/PROVIDER_UNAVAILABLE/0/0/false/false");
        JsonNode summary = read(getAs(f.owner(), "/api/v1/usage/summary").andExpect(status().isOk()));
        assertThat(summary.get("totals").get("failures").asLong()).isEqualTo(2);
    }

    // ---- enforcement of model limits ----------------------------------------------------------------------------------

    @Test
    @DisplayName("monthly token allowance: refused when used up (model not called, REJECTED record), allowed again with overage ALLOW, other tenants unaffected")
    void tokenAllowance() throws Exception {
        String pt = platformToken();
        Fx f = fixture();
        Fx other = fixture();
        UUID tenant = f.org().tenant();
        subscribe(pt, tenant, null, "ACTIVE", Map.of("monthly_input_tokens", 100));

        askOk(f.member(), f.assistant(), null, HELLO);
        int calls = gateway.chats.size();
        ask(f.member(), f.assistant(), null, HELLO).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("QUOTA_EXCEEDED"))
                .andExpect(jsonPath("$.details[0].message").value("monthly_input_tokens"));
        assertThat(gateway.chats).as("the model was not called again").hasSize(calls);
        assertThat(usageRows(tenant, "CHAT")).containsExactly("SUCCESS/-/120/30/true/false", "REJECTED/QUOTA_EXCEEDED/0/0/false/false");
        JsonNode summary = read(getAs(f.owner(), "/api/v1/usage/summary").andExpect(status().isOk()));
        assertThat(summary.get("totals").get("rejections").asLong()).isEqualTo(1);
        assertThat(meter(read(getAs(f.owner(), "/api/v1/subscription")), "monthly_input_tokens").get("level").asText()).isEqualTo("REACHED");
        // an unrelated tenant keeps working
        askOk(other.member(), other.assistant(), null, HELLO);
        // overage ALLOW lets it through again
        subscribe(pt, tenant, null, "ACTIVE", Map.of("monthly_input_tokens", 100, "overage_policy", "ALLOW"));
        askOk(f.member(), f.assistant(), null, HELLO);
        // an embedding allowance stops question embedding and indexing alike
        subscribe(pt, tenant, null, "ACTIVE", Map.of("monthly_embedding_tokens", 1));
        ask(f.member(), f.assistant(), null, HELLO).andExpect(status().isConflict());
        JsonNode upload = upload(f.owner(), f.kb(), alpha());
        processAll();
        indexAll();
        assertThat(adminRows("SELECT processing_status || '/' || coalesce(error_code, '-') FROM knowledge.document_versions WHERE document_id = '"
                + upload.get("documentId").asText() + "'")).containsExactly("FAILED/QUOTA_EXCEEDED");
    }

    @Test
    @DisplayName("rate limit: requests over the per-user limit in a minute get 429 with Retry-After; another user is not affected")
    void rateLimit() throws Exception {
        String pt = platformToken();
        Fx f = fixture();
        subscribe(pt, f.org().tenant(), null, "ACTIVE", Map.of("requests_per_minute_per_user", 1));
        List<Integer> statuses = new ArrayList<>();
        String retryAfter = null;
        for (int i = 0; i < 3; i++) {
            var response = ask(f.member(), f.assistant(), null, HELLO).andReturn().getResponse();
            statuses.add(response.getStatus());
            if (response.getStatus() == 429) {
                retryAfter = response.getHeader("Retry-After");
                assertThat(json.readTree(response.getContentAsString()).get("code").asText()).isEqualTo("RATE_LIMIT_EXCEEDED");
            }
        }
        assertThat(statuses).as("at most one request fits in a minute, so at least one of three is refused").contains(429);
        assertThat(statuses.get(0)).isEqualTo(200);
        assertThat(retryAfter).isNotNull();
        assertThat(Integer.parseInt(retryAfter)).isBetween(1, 60);
        askOk(f.member2(), f.assistant(), null, HELLO);
        assertThat(adminRows("SELECT count(*) FROM usage.usage_records WHERE tenant_id = '" + f.org().tenant() + "' AND status = 'REJECTED' AND error_code = 'RATE_LIMIT_EXCEEDED'").get(0))
                .isNotEqualTo("0");
    }

    @Test
    @DisplayName("a suspended subscription pauses questions and uploads but not reading; reactivating restores them")
    void suspended() throws Exception {
        String pt = platformToken();
        Fx f = fixture();
        UUID tenant = f.org().tenant();
        JsonNode first = askOk(f.member(), f.assistant(), null, HELLO);
        subscribe(pt, tenant, null, "SUSPENDED", Map.of());
        ask(f.member(), f.assistant(), null, HELLO).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SUBSCRIPTION_SUSPENDED"));
        uploadRaw(f.owner(), f.kb(), alpha()).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SUBSCRIPTION_SUSPENDED"));
        getAs(f.member(), "/api/v1/conversations/" + first.get("conversationId").asText()).andExpect(status().isOk());
        getAs(f.owner(), KB_BASE + "/" + f.kb() + "/documents").andExpect(status().isOk());
        assertThat(read(getAs(f.owner(), "/api/v1/subscription")).get("status").asText()).isEqualTo("SUSPENDED");
        assertThat(usageRows(tenant, "CHAT")).contains("REJECTED/SUBSCRIPTION_SUSPENDED/0/0/false/false");
        subscribe(pt, tenant, null, "ACTIVE", Map.of());
        askOk(f.member(), f.assistant(), null, HELLO);
        uploadRaw(f.owner(), f.kb(), alpha()).andExpect(status().isCreated());
    }

    // ---- isolation ----------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("tenants see only their own usage and plan; the platform sees totals per tenant and model but never users or assistants")
    void isolation() throws Exception {
        String pt = platformToken();
        Fx a = fixture();
        Fx b = fixture();
        askOk(a.member(), a.assistant(), null, HELLO);
        askOk(a.member(), a.assistant(), null, HELLO);
        askOk(b.member(), b.assistant(), null, HELLO);

        JsonNode sa = read(getAs(a.owner(), "/api/v1/usage/breakdown?by=kind").andExpect(status().isOk()));
        JsonNode sb = read(getAs(b.owner(), "/api/v1/usage/breakdown?by=kind").andExpect(status().isOk()));
        assertThat(requests(sa, "CHAT")).isEqualTo(2);
        assertThat(requests(sb, "CHAT")).isEqualTo(1);
        // a tenant cannot ask for another tenant's numbers by any parameter
        assertThat(requests(read(getAs(b.owner(), "/api/v1/usage/breakdown?by=kind&tenantId=" + a.org().tenant()).andExpect(status().isOk())), "CHAT")).isEqualTo(1);

        JsonNode byTenant = read(getAs(pt, "/api/v1/platform/usage/breakdown?by=tenant").andExpect(status().isOk()));
        long forA = 0;
        long forB = 0;
        for (JsonNode row : byTenant.get("rows")) {
            if (a.org().tenant().toString().equals(row.get("key").asText())) {
                forA = row.get("totals").get("requests").asLong();
                assertThat(row.get("label").asText()).startsWith("Tenant ");
            }
            if (b.org().tenant().toString().equals(row.get("key").asText())) {
                forB = row.get("totals").get("requests").asLong();
            }
        }
        assertThat(forA).isGreaterThan(forB);
        JsonNode one = read(getAs(pt, "/api/v1/platform/usage/summary?tenantId=" + b.org().tenant()).andExpect(status().isOk()));
        assertThat(one.get("totals").get("requests").asLong()).isEqualTo(forB);
        getAs(pt, "/api/v1/platform/usage/breakdown?by=user").andExpect(status().isBadRequest());
        getAs(pt, "/api/v1/platform/usage/breakdown?by=assistant").andExpect(status().isBadRequest());
        getAs(pt, "/api/v1/platform/usage/breakdown?by=model").andExpect(status().isOk());
        getAs(a.owner(), "/api/v1/platform/usage/summary").andExpect(status().isForbidden());
        getAs(a.owner(), "/api/v1/platform/tenants/" + b.org().tenant() + "/subscription").andExpect(status().isForbidden());
        // tenant A's plan is not readable by tenant B, even when it is named
        String planId = createPlan(pt, planCode(), Map.of("max_users", 77)).get("id").asText();
        subscribe(pt, a.org().tenant(), UUID.fromString(planId), "ACTIVE", Map.of());
        assertThat(read(getAs(b.owner(), "/api/v1/subscription")).get("plan").get("code").asText()).isEqualTo("DEFAULT");
        assertThat(adminRows("SELECT count(*) FROM usage.usage_records WHERE tenant_id = '" + a.org().tenant() + "'").get(0)).isNotEqualTo("0");
    }

    private static long requests(JsonNode breakdown, String key) {
        for (JsonNode row : breakdown.get("rows")) {
            if (key.equals(row.get("key").asText())) {
                return row.get("totals").get("requests").asLong();
            }
        }
        return 0;
    }
}
