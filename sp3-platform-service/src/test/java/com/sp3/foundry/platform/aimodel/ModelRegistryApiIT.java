package com.sp3.foundry.platform.aimodel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sp3.foundry.platform.aimodel.gateway.ChatRequest;
import com.sp3.foundry.platform.aimodel.gateway.ChatResult;
import com.sp3.foundry.platform.aimodel.gateway.Credential;
import com.sp3.foundry.platform.aimodel.gateway.GatewayErrorCode;
import com.sp3.foundry.platform.aimodel.gateway.GatewayException;
import com.sp3.foundry.platform.aimodel.gateway.ProviderAdapter;
import com.sp3.foundry.platform.aimodel.gateway.SecretResolver;
import com.sp3.foundry.platform.aimodel.gateway.Usage;
import com.sp3.foundry.platform.identity.password.PasswordService;
import com.sp3.foundry.platform.testsupport.TestDatabase;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * End-to-end tests of EPIC-03 slice 3a against a real PostgreSQL database and the real token pipeline: permissions,
 * the provider lifecycle (approval and secret reference before activation), secret handling, the catalogue, price
 * rules, version conflicts, tenant model access, tenant isolation and the immediate effect of losing access.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ModelRegistryApiIT {

    private static final TestDatabase DB = TestDatabase.create();
    private static final KeyPair KEY = generateKey();
    private static final String PASSWORD = "Correct-horse-battery-1";
    private static final String SECRET_NAME = "projects/sp3-test-project/secrets/provider-api-key/versions/latest";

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
    }

    @Autowired MockMvc mvc;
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

    private UUID anyPlatformUser() {
        return jdbc.queryForObject("SELECT user_id FROM identity.users WHERE user_type = 'PLATFORM' ORDER BY created_at LIMIT 1", UUID.class);
    }

    private UUID createTenant(String status) {
        UUID id = UUID.randomUUID();
        String slug = "t" + uniq();
        jdbc.update("INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES (?, ?, ?, ?, ?, ?)",
                id, "Tenant " + slug, slug, "contact-" + slug + "@example.test", anyPlatformUser(), anyPlatformUser());
        if (!"PENDING".equals(status)) {
            jdbc.update("UPDATE platform.tenants SET status = 'ACTIVE' WHERE tenant_id = ?", id);
            if (!"ACTIVE".equals(status)) {
                jdbc.update("UPDATE platform.tenants SET status = ? WHERE tenant_id = ?", status, id);
            }
        }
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
        UUID tenant = createTenant("ACTIVE");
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

    private ResultActions send(MockHttpServletRequestBuilder request, String token, String ifMatch, Object body) throws Exception {
        MockHttpServletRequestBuilder b = request.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body));
        if (ifMatch != null) {
            b = b.header("If-Match", ifMatch);
        }
        return mvc.perform(b);
    }

    private static String etagOf(JsonNode resource) {
        return "\"" + resource.get("version").asLong() + "\"";
    }

    private JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private static Map<String, Object> map(Object... keyValues) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            m.put((String) keyValues[i], keyValues[i + 1]);
        }
        return m;
    }

    private JsonNode createProvider(String token) throws Exception {
        return read(send(post("/api/v1/platform/model-providers"), token, null, map("code", "P" + uniq().toUpperCase(), "name", "Test provider"))
                .andExpect(status().isCreated()).andExpect(header().exists("ETag")));
    }

    /** Approves, sets the secret reference and activates; returns the final provider resource. */
    private JsonNode activateProvider(String token, JsonNode provider) throws Exception {
        String base = "/api/v1/platform/model-providers/" + provider.get("providerId").asText();
        JsonNode approved = read(send(post(base + "/approval"), token, etagOf(provider), map("note", "Terms reviewed")).andExpect(status().isOk()));
        JsonNode withSecret = read(send(put(base + "/secret-reference"), token, etagOf(approved), map("secretReference", SECRET_NAME)).andExpect(status().isOk()));
        return read(send(patch(base + "/status"), token, etagOf(withSecret), map("status", "ACTIVE")).andExpect(status().isOk()));
    }

    private JsonNode createChatModel(String token, JsonNode provider) throws Exception {
        return read(send(post("/api/v1/platform/models"), token, null, map("providerId", provider.get("providerId").asText(),
                "modelCode", "chat-" + uniq(), "displayName", "Chat model", "supportsChat", true, "supportsStreaming", true,
                "contextWindowTokens", 128000)).andExpect(status().isCreated()));
    }

    private JsonNode createEmbeddingModel(String token, JsonNode provider) throws Exception {
        return read(send(post("/api/v1/platform/models"), token, null, map("providerId", provider.get("providerId").asText(),
                "modelCode", "embed-" + uniq(), "displayName", "Embedding model", "supportsEmbedding", true, "embeddingDimensions", 1536))
                .andExpect(status().isCreated()));
    }

    private JsonNode activateModel(String token, JsonNode model) throws Exception {
        return read(send(patch("/api/v1/platform/models/" + model.get("modelId").asText() + "/status"), token, etagOf(model),
                map("status", "ACTIVE")).andExpect(status().isOk()));
    }

    private ResultActions enable(String token, UUID tenant, JsonNode model, String purpose, boolean enabled) throws Exception {
        return send(put("/api/v1/tenants/" + tenant + "/model-access"), token, null,
                map("modelId", model.get("modelId").asText(), "purpose", purpose, "enabled", enabled));
    }

    // ---- permissions ----------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("permissions: only platform administrators manage models; owners and admins read their tenant's models; members, reviewers and anonymous callers are refused")
    void permissionMatrix() throws Exception {
        Org org = org();
        String platform = tok(platformAdmin());
        String[] platformPaths = {"/api/v1/platform/model-providers", "/api/v1/platform/models", "/api/v1/tenants/" + org.tenant() + "/model-access"};
        for (String path : platformPaths) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            getAs(platform, path).andExpect(status().isOk());
            for (User tenantUser : new User[] {org.owner(), org.admin(), org.member(), org.reviewer()}) {
                getAs(tok(tenantUser), path).andExpect(status().isForbidden());
            }
        }
        mvc.perform(get("/api/v1/models")).andExpect(status().isUnauthorized());
        getAs(tok(org.owner()), "/api/v1/models").andExpect(status().isOk());
        getAs(tok(org.admin()), "/api/v1/models").andExpect(status().isOk());
        getAs(tok(org.member()), "/api/v1/models").andExpect(status().isForbidden());
        getAs(tok(org.reviewer()), "/api/v1/models").andExpect(status().isForbidden());
        getAs(platform, "/api/v1/models").andExpect(status().isForbidden());
        send(post("/api/v1/platform/model-providers"), tok(org.owner()), null, map("code", "NOPE", "name", "x")).andExpect(status().isForbidden());
        send(put("/api/v1/tenants/" + org.tenant() + "/model-access"), tok(org.owner()), null,
                map("modelId", UUID.randomUUID().toString(), "purpose", "CHAT")).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("access is lost immediately: a deactivated platform administrator is refused with a token that is still valid")
    void lostAccessTakesEffectImmediately() throws Exception {
        User admin = platformAdmin();
        String token = tok(admin);
        getAs(token, "/api/v1/platform/model-providers").andExpect(status().isOk());
        jdbc.update("UPDATE identity.users SET status = 'DEACTIVATED' WHERE user_id = ?", admin.id());
        getAs(token, "/api/v1/platform/model-providers").andExpect(status().is4xxClientError());
        send(post("/api/v1/platform/model-providers"), token, null, map("code", "P" + uniq().toUpperCase(), "name", "x"))
                .andExpect(status().is4xxClientError());
    }

    // ---- provider lifecycle ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("provider: created disabled, cannot be activated before approval and secret reference, then can; duplicate and invalid codes refused")
    void providerLifecycle() throws Exception {
        String token = tok(platformAdmin());
        JsonNode provider = createProvider(token);
        assertThat(provider.get("status").asText()).isEqualTo("DISABLED");
        assertThat(provider.get("approved").asBoolean()).isFalse();
        assertThat(provider.get("secretConfigured").asBoolean()).isFalse();
        assertThat(provider.get("connectTimeoutMs").asInt()).isEqualTo(5000);
        assertThat(provider.get("maxRetries").asInt()).isEqualTo(2);

        String base = "/api/v1/platform/model-providers/" + provider.get("providerId").asText();
        send(patch(base + "/status"), token, etagOf(provider), map("status", "ACTIVE"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROVIDER_NOT_APPROVED"));
        JsonNode approved = read(send(post(base + "/approval"), token, etagOf(provider), map("note", "Terms, residency and retention reviewed"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.approved").value(true)));
        assertThat(approved.get("approvedBy").asText()).isNotBlank();
        send(patch(base + "/status"), token, etagOf(approved), map("status", "ACTIVE"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROVIDER_SECRET_MISSING"));
        JsonNode withSecret = read(send(put(base + "/secret-reference"), token, etagOf(approved), map("secretReference", SECRET_NAME))
                .andExpect(status().isOk()).andExpect(jsonPath("$.secretConfigured").value(true)));
        JsonNode active = read(send(patch(base + "/status"), token, etagOf(withSecret), map("status", "ACTIVE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE")));
        send(patch(base + "/status"), token, etagOf(active), map("status", "DISABLED")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DISABLED"));

        send(post("/api/v1/platform/model-providers"), token, null, map("code", provider.get("code").asText(), "name", "Again"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROVIDER_CODE_CONFLICT"));
        for (String bad : new String[] {"openai", "X", "1ABC", "OPEN-AI"}) {
            send(post("/api/v1/platform/model-providers"), token, null, map("code", bad, "name", "Bad"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("code"));
        }
        send(post("/api/v1/platform/model-providers"), token, null, map("code", "P" + uniq().toUpperCase(), "name", "Bad", "maxRetries", 9))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("maxRetries"));
        send(patch(base + "/status"), token, etagOf(provider), map("status", "PAUSED")).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("secret reference: only names are accepted, a pasted key is refused without being echoed, the audit entry holds no reference")
    void secretReferenceHandling() throws Exception {
        String token = tok(platformAdmin());
        JsonNode provider = createProvider(token);
        String base = "/api/v1/platform/model-providers/" + provider.get("providerId").asText();
        String pasted = "sk-proj-ThisLooksLikeARealApiKey1234567890";
        String refusal = send(put(base + "/secret-reference"), token, etagOf(provider), map("secretReference", pasted))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("secretReference"))
                .andReturn().getResponse().getContentAsString();
        assertThat(refusal).doesNotContain(pasted).doesNotContain("ThisLooksLike");
        // The environment-variable scheme is only for the local profile; these tests do not run with it.
        send(put(base + "/secret-reference"), token, etagOf(provider), map("secretReference", "env:SP3_OPENAI_API_KEY")).andExpect(status().isBadRequest());
        send(put(base + "/secret-reference"), token, etagOf(provider), map("secretReference", " ")).andExpect(status().isBadRequest());

        JsonNode saved = read(send(put(base + "/secret-reference"), token, etagOf(provider), map("secretReference", SECRET_NAME)).andExpect(status().isOk()));
        assertThat(saved.get("version").asLong()).isGreaterThan(provider.get("version").asLong());
        String details = DB.adminJdbc().queryForObject("SELECT details_json::text FROM governance.audit_logs WHERE action = 'MODEL_PROVIDER_SECRET_REF_SET' AND resource_id = ?",
                String.class, provider.get("providerId").asText());
        assertThat(details).contains("SECRET_MANAGER").doesNotContain("projects/").doesNotContain(SECRET_NAME);
    }

    @Test
    @DisplayName("versions: a missing If-Match is 428, a malformed one 400, a stale one 409 and only one of two competing changes wins")
    void versionHandling() throws Exception {
        String token = tok(platformAdmin());
        JsonNode provider = createProvider(token);
        String base = "/api/v1/platform/model-providers/" + provider.get("providerId").asText();
        send(patch(base), token, null, map("name", "No header")).andExpect(status().isPreconditionRequired());
        send(patch(base), token, "abc", map("name", "Bad header")).andExpect(status().isBadRequest());
        JsonNode renamed = read(send(patch(base), token, etagOf(provider), map("name", "Renamed", "readTimeoutMs", 90000))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Renamed")).andExpect(jsonPath("$.readTimeoutMs").value(90000)));
        send(patch(base), token, etagOf(provider), map("name", "Stale")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROVIDER_VERSION_CONFLICT"));
        assertThat(read(getAs(token, base)).get("name").asText()).isEqualTo("Renamed");
        // An update that changes nothing does not move the version.
        JsonNode same = read(send(patch(base), token, etagOf(renamed), map("name", "Renamed")).andExpect(status().isOk()));
        assertThat(same.get("version").asLong()).isEqualTo(renamed.get("version").asLong());
        send(patch(base), token, etagOf(renamed), map("connectTimeoutMs", 5)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details[0].field").value("connectTimeoutMs"));
        getAs(token, "/api/v1/platform/model-providers/" + UUID.randomUUID()).andExpect(status().isNotFound());
    }

    // ---- catalogue ------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("catalogue: capability rules, immutable identity, duplicate and unknown provider, status and listing filters")
    void catalogueRules() throws Exception {
        String token = tok(platformAdmin());
        JsonNode provider = createProvider(token);
        String providerId = provider.get("providerId").asText();
        JsonNode chat = createChatModel(token, provider);
        JsonNode embedding = createEmbeddingModel(token, provider);
        assertThat(chat.get("status").asText()).isEqualTo("DISABLED");
        assertThat(embedding.get("embeddingDimensions").asInt()).isEqualTo(1536);

        send(post("/api/v1/platform/models"), token, null, map("providerId", providerId, "modelCode", chat.get("modelCode").asText(),
                "displayName", "Dup", "supportsChat", true)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MODEL_CODE_CONFLICT"));
        send(post("/api/v1/platform/models"), token, null, map("providerId", UUID.randomUUID().toString(), "modelCode", "x1",
                "displayName", "Orphan", "supportsChat", true)).andExpect(status().isNotFound());
        send(post("/api/v1/platform/models"), token, null, map("providerId", providerId, "modelCode", "no-purpose", "displayName", "N"))
                .andExpect(status().isBadRequest());
        send(post("/api/v1/platform/models"), token, null, map("providerId", providerId, "modelCode", "emb-no-size", "displayName", "N",
                "supportsEmbedding", true)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("embeddingDimensions"));
        send(post("/api/v1/platform/models"), token, null, map("providerId", providerId, "modelCode", "chat-with-size", "displayName", "N",
                "supportsChat", true, "embeddingDimensions", 768)).andExpect(status().isBadRequest());
        send(post("/api/v1/platform/models"), token, null, map("providerId", providerId, "modelCode", "emb-stream", "displayName", "N",
                "supportsEmbedding", true, "embeddingDimensions", 8, "supportsStreaming", true)).andExpect(status().isBadRequest());
        send(post("/api/v1/platform/models"), token, null, map("providerId", providerId, "modelCode", "bad code!", "displayName", "N",
                "supportsChat", true)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("modelCode"));

        String base = "/api/v1/platform/models/" + chat.get("modelId").asText();
        JsonNode updated = read(send(patch(base), token, etagOf(chat), map("displayName", "Chat model v2", "supportsStructuredOutput", true, "maxOutputTokens", 4096))
                .andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("Chat model v2")).andExpect(jsonPath("$.supportsStructuredOutput").value(true)));
        assertThat(updated.get("modelCode").asText()).isEqualTo(chat.get("modelCode").asText());
        send(patch(base), token, etagOf(chat), map("displayName", "Stale")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MODEL_VERSION_CONFLICT"));
        String embedBase = "/api/v1/platform/models/" + embedding.get("modelId").asText();
        send(patch(embedBase), token, etagOf(embedding), map("supportsStreaming", true)).andExpect(status().isBadRequest());

        JsonNode active = activateModel(token, updated);
        assertThat(active.get("status").asText()).isEqualTo("ACTIVE");

        getAs(token, "/api/v1/platform/models?providerId=" + providerId).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2));
        getAs(token, "/api/v1/platform/models?providerId=" + providerId + "&status=ACTIVE").andExpect(jsonPath("$.totalElements").value(1));
        getAs(token, "/api/v1/platform/models?providerId=" + providerId + "&purpose=EMBEDDING").andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].modelId").value(embedding.get("modelId").asText()));
        getAs(token, "/api/v1/platform/models?providerId=" + providerId + "&q=v2").andExpect(jsonPath("$.totalElements").value(1));
        getAs(token, "/api/v1/platform/models?providerId=" + providerId + "&q=%25").andExpect(jsonPath("$.totalElements").value(0));
        getAs(token, "/api/v1/platform/models?providerId=" + providerId + "&size=1&page=1").andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.totalPages").value(2));
        getAs(token, "/api/v1/platform/models?status=BOGUS").andExpect(status().isBadRequest());
        getAs(token, "/api/v1/platform/models?size=0").andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("price: an estimate needs currency and a date that is not in the future; negative values are refused; empty clears it")
    void priceRules() throws Exception {
        String token = tok(platformAdmin());
        JsonNode model = createChatModel(token, createProvider(token));
        String path = "/api/v1/platform/models/" + model.get("modelId").asText() + "/price";
        send(put(path), token, etagOf(model), map("inputPricePerMillion", "1.5")).andExpect(status().isBadRequest());
        send(put(path), token, etagOf(model), map("inputPricePerMillion", "-1", "currency", "USD", "asOf", "2026-01-01")).andExpect(status().isBadRequest());
        send(put(path), token, etagOf(model), map("inputPricePerMillion", "1.5", "currency", "usd1", "asOf", "2026-01-01")).andExpect(status().isBadRequest());
        send(put(path), token, etagOf(model), map("inputPricePerMillion", "1.5", "currency", "USD", "asOf", "2999-01-01")).andExpect(status().isBadRequest());
        send(put(path), token, etagOf(model), map("inputPricePerMillion", "1.1234567", "currency", "USD", "asOf", "2026-01-01")).andExpect(status().isBadRequest());
        JsonNode priced = read(send(put(path), token, etagOf(model), map("inputPricePerMillion", "1.5", "outputPricePerMillion", "6", "currency", "usd", "asOf", "2026-01-01"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.priceCurrency").value("USD")).andExpect(jsonPath("$.priceAsOf").value("2026-01-01")));
        assertThat(priced.get("inputPricePerMillion").decimalValue().doubleValue()).isEqualTo(1.5);
        send(put(path), token, etagOf(priced), map()).andExpect(status().isOk()).andExpect(jsonPath("$.priceCurrency").doesNotExist())
                .andExpect(jsonPath("$.inputPricePerMillion").doesNotExist());
    }

    // ---- tenant access --------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("tenant access: nothing is available until enabled; enabling needs an active model and provider; the tenant sees only enabled, active models without prices or secrets")
    void tenantAccessEndToEnd() throws Exception {
        Org org = org();
        String platform = tok(platformAdmin());
        String owner = tok(org.owner());
        JsonNode provider = createProvider(platform);
        JsonNode chat = createChatModel(platform, provider);
        JsonNode embedding = createEmbeddingModel(platform, provider);
        getAs(owner, "/api/v1/models").andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));

        enable(platform, org.tenant(), chat, "CHAT", true).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MODEL_NOT_ACTIVE"));
        JsonNode activeChat = activateModel(platform, chat);
        enable(platform, org.tenant(), activeChat, "CHAT", true).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROVIDER_NOT_ACTIVE"));
        JsonNode activeProvider = activateProvider(platform, provider);
        assertThat(activeProvider.get("status").asText()).isEqualTo("ACTIVE");

        enable(platform, org.tenant(), activeChat, "EMBEDDING", true).andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("purpose"));
        enable(platform, org.tenant(), activeChat, "SUMMARY", true).andExpect(status().isBadRequest());
        send(put("/api/v1/tenants/" + org.tenant() + "/model-access"), platform, null, map("purpose", "CHAT")).andExpect(status().isBadRequest());
        send(put("/api/v1/tenants/" + org.tenant() + "/model-access"), platform, null, map("modelId", UUID.randomUUID().toString(), "purpose", "CHAT")).andExpect(status().isNotFound());
        enable(platform, org.tenant(), activeChat, "CHAT", true).andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(true));
        enable(platform, org.tenant(), activeChat, "CHAT", true).andExpect(status().isOk()); // idempotent

        String body = getAs(owner, "/api/v1/models").andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].purpose").value("CHAT")).andExpect(jsonPath("$[0].supportsStreaming").value(true))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContainIgnoringCase("price").doesNotContainIgnoringCase("secret").doesNotContain("projects/");
        getAs(tok(org.admin()), "/api/v1/models?purpose=CHAT").andExpect(jsonPath("$.length()").value(1));
        getAs(owner, "/api/v1/models?purpose=EMBEDDING").andExpect(jsonPath("$.length()").value(0));
        getAs(owner, "/api/v1/models?purpose=BOGUS").andExpect(status().isBadRequest());

        JsonNode activeEmbedding = activateModel(platform, embedding);
        enable(platform, org.tenant(), activeEmbedding, "EMBEDDING", true).andExpect(status().isOk());
        getAs(owner, "/api/v1/models").andExpect(jsonPath("$.length()").value(2));
        getAs(platform, "/api/v1/tenants/" + org.tenant() + "/model-access").andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));

        // Disabling a tenant's access, a model or the provider each removes the model from the tenant's list at once.
        enable(platform, org.tenant(), activeEmbedding, "EMBEDDING", false).andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false));
        getAs(owner, "/api/v1/models").andExpect(jsonPath("$.length()").value(1));
        send(patch("/api/v1/platform/models/" + activeChat.get("modelId").asText() + "/status"), platform, etagOf(activeChat), map("status", "DISABLED")).andExpect(status().isOk());
        getAs(owner, "/api/v1/models").andExpect(jsonPath("$.length()").value(0));
        JsonNode reloaded = read(getAs(platform, "/api/v1/platform/models/" + activeChat.get("modelId").asText()));
        activateModel(platform, reloaded);
        getAs(owner, "/api/v1/models").andExpect(jsonPath("$.length()").value(1));
        send(patch("/api/v1/platform/model-providers/" + provider.get("providerId").asText() + "/status"), platform,
                etagOf(read(getAs(platform, "/api/v1/platform/model-providers/" + provider.get("providerId").asText()))), map("status", "DISABLED")).andExpect(status().isOk());
        getAs(owner, "/api/v1/models").andExpect(jsonPath("$.length()").value(0));
        // Disabling is always allowed, even when the provider is no longer active.
        enable(platform, org.tenant(), reloaded, "CHAT", false).andExpect(status().isOk());

        Long audited = DB.adminJdbc().queryForObject("SELECT count(*) FROM governance.audit_logs WHERE action = 'TENANT_MODEL_ACCESS_CHANGED' AND tenant_id = ?", Long.class, org.tenant());
        assertThat(audited).isGreaterThanOrEqualTo(4L);
    }

    @Test
    @DisplayName("tenant isolation: another tenant's users never see a model enabled for someone else, and a closed tenant cannot be changed")
    void tenantIsolation() throws Exception {
        Org a = org();
        Org b = org();
        String platform = tok(platformAdmin());
        JsonNode provider = activateProvider(platform, createProvider(platform));
        JsonNode model = activateModel(platform, createChatModel(platform, provider));
        enable(platform, a.tenant(), model, "CHAT", true).andExpect(status().isOk());
        getAs(tok(a.owner()), "/api/v1/models").andExpect(jsonPath("$.length()").value(1));
        getAs(tok(b.owner()), "/api/v1/models").andExpect(jsonPath("$.length()").value(0));
        getAs(platform, "/api/v1/tenants/" + b.tenant() + "/model-access").andExpect(jsonPath("$.length()").value(0));
        getAs(platform, "/api/v1/tenants/" + UUID.randomUUID() + "/model-access").andExpect(status().isNotFound());
        UUID closed = createTenant("CLOSED");
        enable(platform, closed, model, "CHAT", true).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TENANT_CLOSED"));
        enable(platform, UUID.randomUUID(), model, "CHAT", true).andExpect(status().isNotFound());
    }

    /**
     * TEST-ONLY parts for the connection-test endpoint: an adapter for the provider code TESTPROV and a resolver for the
     * test project's secret names. They never exist outside the test context, and they prove only the platform's own
     * wiring (permissions, rules, audit, error mapping), not any real provider.
     */
    @TestConfiguration
    static class TestOnlyGatewayParts {
        static final AtomicReference<GatewayErrorCode> FAIL_WITH = new AtomicReference<>();

        @Bean
        ProviderAdapter testOnlyAdapter() {
            return new ProviderAdapter() {
                @Override public String providerCode() { return "TESTPROV"; }

                @Override
                public ChatResult chat(String modelCode, ChatRequest request, Credential credential, int connectTimeoutMs, int readTimeoutMs) {
                    GatewayErrorCode failure = FAIL_WITH.get();
                    if (failure != null) {
                        throw new GatewayException(failure);
                    }
                    return new ChatResult("ok", new Usage(5, 1), "TESTPROV", modelCode, 0);
                }
            };
        }

        @Bean
        SecretResolver testOnlySecretResolver() {
            return new SecretResolver() {
                @Override public boolean supports(String reference) { return reference.startsWith("projects/sp3-test-project/"); }

                @Override public Credential resolve(String reference) { return new Credential("test-only-credential"); }
            };
        }
    }

    @Test
    @DisplayName("test connection: needs the manage permission and a secret reference, works before activation, reports failures as data, never returns the reply, and is audited")
    void connectionTest() throws Exception {
        Org org = org();
        String platform = tok(platformAdmin());
        JsonNode provider = read(send(post("/api/v1/platform/model-providers"), platform, null,
                map("code", "TESTPROV", "name", "Test provider", "maxRetries", 0)).andExpect(status().isCreated()));
        JsonNode chat = createChatModel(platform, provider);
        JsonNode embedding = createEmbeddingModel(platform, provider);
        String path = "/api/v1/platform/models/" + chat.get("modelId").asText() + "/test-connection";

        mvc.perform(post(path)).andExpect(status().isUnauthorized());
        mvc.perform(post(path).header("Authorization", "Bearer " + tok(org.owner()))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/platform/models/" + UUID.randomUUID() + "/test-connection").header("Authorization", "Bearer " + platform))
                .andExpect(status().isNotFound());
        mvc.perform(post(path).header("Authorization", "Bearer " + platform))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROVIDER_SECRET_MISSING"));

        String providerBase = "/api/v1/platform/model-providers/" + provider.get("providerId").asText();
        send(put(providerBase + "/secret-reference"), platform, etagOf(provider), map("secretReference", SECRET_NAME)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/platform/models/" + embedding.get("modelId").asText() + "/test-connection").header("Authorization", "Bearer " + platform))
                .andExpect(status().isBadRequest());

        TestOnlyGatewayParts.FAIL_WITH.set(null);
        String okBody = mvc.perform(post(path).header("Authorization", "Bearer " + platform))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true)).andExpect(jsonPath("$.inputTokens").value(5))
                .andExpect(jsonPath("$.outputTokens").value(1)).andExpect(jsonPath("$.providerCode").value("TESTPROV"))
                .andReturn().getResponse().getContentAsString();
        assertThat(okBody).doesNotContain("test-only-credential").doesNotContain(SECRET_NAME).doesNotContain("\"reply\"");

        try {
            TestOnlyGatewayParts.FAIL_WITH.set(GatewayErrorCode.TIMEOUT);
            mvc.perform(post(path).header("Authorization", "Bearer " + platform))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(false)).andExpect(jsonPath("$.errorCode").value("TIMEOUT"));
        } finally {
            TestOnlyGatewayParts.FAIL_WITH.set(null);
        }

        Long tests = DB.adminJdbc().queryForObject("SELECT count(*) FROM governance.audit_logs WHERE action = 'MODEL_CONNECTION_TESTED' AND resource_id = ?",
                Long.class, chat.get("modelId").asText());
        assertThat(tests).isEqualTo(2L);
        String details = DB.adminJdbc().queryForObject("SELECT string_agg(details_json::text, ' ') FROM governance.audit_logs WHERE action = 'MODEL_CONNECTION_TESTED' AND resource_id = ?",
                String.class, chat.get("modelId").asText());
        assertThat(details).doesNotContain(SECRET_NAME).doesNotContain("test-only-credential").contains("TIMEOUT");
    }
}
