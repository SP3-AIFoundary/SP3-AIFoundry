package com.sp3.foundry.platform.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sp3.foundry.platform.security.Permissions;
import com.sp3.foundry.platform.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * End-to-end API tests against a real PostgreSQL 16: migrations run as the schema owner while the application
 * itself connects as the least-privilege runtime role, exactly as in a real deployment.
 *
 * <p>Authentication is simulated with Spring Security's test support (test-only). The production decoder
 * rejects every token until EPIC-02 configures an identity provider; see {@link #unauthenticatedIsRejected}.
 */
@SpringBootTest
@AutoConfigureMockMvc
class TenantApiIT {

    private static final TestDatabase DB = TestDatabase.create();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("SP3_DB_URL", DB::jdbcUrl);
        r.add("SP3_DB_USER", DB::appRole);
        r.add("SP3_DB_PASSWORD", DB::appPassword);
        r.add("SP3_MIGRATOR_USER", DB::adminUser);
        r.add("SP3_MIGRATOR_PASSWORD", DB::adminPassword);
        r.add("SP3_APP_ROLE", DB::appRole);
        // This class tests the deny-all default: make sure no developer-machine signing key or bootstrap account
        // from the environment can switch real authentication on.
        r.add("SP3_JWT_PRIVATE_KEY", () -> "");
        r.add("SP3_JWT_PRIVATE_KEY_FILE", () -> "");
        r.add("SP3_BOOTSTRAP_ADMIN_EMAIL", () -> "");
        r.add("SP3_BOOTSTRAP_ADMIN_PASSWORD", () -> "");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    private static final UUID ADMIN = UUID.fromString("00000000-0000-0000-0000-00000000ad01");

    private static RequestPostProcessor manager() {
        return jwt().jwt(j -> j.subject(ADMIN.toString()))
                .authorities(new SimpleGrantedAuthority(Permissions.TENANT_MANAGE));
    }

    private static RequestPostProcessor reader() {
        return jwt().jwt(j -> j.subject(ADMIN.toString()))
                .authorities(new SimpleGrantedAuthority(Permissions.TENANT_READ));
    }

    private static RequestPostProcessor noPermissions() {
        return jwt().jwt(j -> j.subject(ADMIN.toString())).authorities(List.of());
    }

    /** Runs DDL as the schema owner (the app's runtime role deliberately cannot). */
    private static void adminSql(String... statements) throws Exception {
        try (Connection c = DriverManager.getConnection(DB.jdbcUrl(), DB.adminUser(), DB.adminPassword());
             Statement st = c.createStatement()) {
            for (String sql : statements) {
                st.execute(sql);
            }
        }
    }

    private static String slug() {
        return "t" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** The authenticated administrator must exist in identity.users (actor columns are foreign keys since EPIC-02). */
    @BeforeEach
    void ensureAdminUserExists() {
        jdbc.update("INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) "
                + "VALUES (?::uuid, 'admin@example.test', 'Test admin', 'PLATFORM', 'ACTIVE', 'not-a-real-hash') "
                + "ON CONFLICT (user_id) DO NOTHING", ADMIN.toString());
    }

    private String body(Map<String, Object> m) throws Exception {
        return json.writeValueAsString(m);
    }

    private ResultActions createTenant(String slug) throws Exception {
        return mvc.perform(post("/api/v1/tenants").with(manager()).contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("name", "Acme " + slug, "slug", slug, "ownerContactEmail", "Owner@Example.com"))));
    }

    private JsonNode created(String slug) throws Exception {
        String out = createTenant(slug).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(out);
    }

    private ResultActions changeStatus(JsonNode tenant, String target, String reason, String ifMatch) throws Exception {
        Map<String, Object> m = reason == null ? Map.of("status", target) : Map.of("status", target, "reason", reason);
        var req = patch("/api/v1/tenants/" + tenant.get("tenantId").asText() + "/status")
                .with(manager()).contentType(MediaType.APPLICATION_JSON).content(body(m));
        if (ifMatch != null) {
            req.header("If-Match", ifMatch);
        }
        return mvc.perform(req);
    }

    private ResultActions changeStatus(JsonNode tenant, String target, String reason) throws Exception {
        return changeStatus(tenant, target, reason, "\"" + tenant.get("version").asLong() + "\"");
    }

    private JsonNode read(ResultActions a) throws Exception {
        return json.readTree(a.andReturn().getResponse().getContentAsString());
    }

    private long auditCount(String tenantId, String action, String outcome) {
        return DB.adminJdbc().queryForObject(
                "SELECT count(*) FROM governance.audit_logs WHERE tenant_id = ?::uuid AND action = ? AND outcome = ?",
                Long.class, tenantId, action, outcome);
    }

    // ---------- authentication / authorisation ----------

    @Test
    @DisplayName("no token: 401 in the standard error contract with a trace ID")
    void unauthenticatedIsRejected() throws Exception {
        mvc.perform(get("/api/v1/tenants"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.traceId", notNullValue()))
                .andExpect(header().exists("X-Correlation-Id"));
    }

    @Test
    @DisplayName("any bearer token is rejected while no identity provider is configured (deny-all default)")
    void bearerTokenIsRejectedWithoutIdentityProvider() throws Exception {
        mvc.perform(get("/api/v1/tenants").header("Authorization", "Bearer anything.at.all"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("authenticated user without permissions gets 403 on every endpoint")
    void noPermissionIsForbidden() throws Exception {
        String id = UUID.randomUUID().toString();
        mvc.perform(get("/api/v1/tenants").with(noPermissions())).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/api/v1/tenants/" + id).with(noPermissions())).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/tenants").with(noPermissions()).contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("name", "X", "slug", slug(), "ownerContactEmail", "a@b.co"))))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/tenants/" + id).with(noPermissions()).header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}")).andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/tenants/" + id + "/status").with(noPermissions()).header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("read-only permission can view but cannot create or modify, and nothing is written")
    void readOnlyCannotModify() throws Exception {
        JsonNode t = created(slug());
        String id = t.get("tenantId").asText();
        mvc.perform(get("/api/v1/tenants/" + id).with(reader())).andExpect(status().isOk());
        mvc.perform(get("/api/v1/tenants").with(reader())).andExpect(status().isOk());

        String newSlug = slug();
        mvc.perform(post("/api/v1/tenants").with(reader()).contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("name", "X", "slug", newSlug, "ownerContactEmail", "a@b.co"))))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/tenants/" + id + "/status").with(reader()).header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/tenants/" + id).with(reader()).header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Hacked\"}"))
                .andExpect(status().isForbidden());

        assertThat(jdbc.queryForObject("SELECT count(*) FROM platform.tenants WHERE slug = ?", Long.class, newSlug)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM platform.tenants WHERE tenant_id = ?::uuid", String.class, id))
                .isEqualTo("PENDING");
    }

    @Test
    @DisplayName("a token whose subject is not a user UUID cannot perform audited admin actions")
    void actorMustBeIdentifiable() throws Exception {
        RequestPostProcessor badSubject = jwt().jwt(j -> j.subject("not-a-uuid"))
                .authorities(new SimpleGrantedAuthority(Permissions.TENANT_MANAGE));
        mvc.perform(post("/api/v1/tenants").with(badSubject).contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("name", "X", "slug", slug(), "ownerContactEmail", "a@b.co"))))
                .andExpect(status().isForbidden());
    }

    // ---------- create ----------

    @Test
    @DisplayName("create: 201, server-assigned id, PENDING, actor recorded, e-mail normalised, audited")
    void createSucceeds() throws Exception {
        String slug = slug();
        createTenant(slug)
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", org.hamcrest.Matchers.startsWith("/api/v1/tenants/")))
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.tenantId", notNullValue()))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.slug").value(slug))
                .andExpect(jsonPath("$.ownerContactEmail").value("owner@example.com"))
                .andExpect(jsonPath("$.createdBy").value(ADMIN.toString()))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.allowedTransitions", hasItem("ACTIVE")))
                .andExpect(jsonPath("$.allowedTransitions", hasItem("CLOSED")));

        String tenantId = jdbc.queryForObject("SELECT tenant_id::text FROM platform.tenants WHERE slug = ?", String.class, slug);
        assertThat(auditCount(tenantId, "TENANT_CREATED", "SUCCESS")).isEqualTo(1);
    }

    @Test
    @DisplayName("create: duplicate slug is rejected with 409")
    void duplicateSlugRejected() throws Exception {
        String slug = slug();
        created(slug);
        createTenant(slug).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TENANT_SLUG_CONFLICT"));
    }

    @Test
    @DisplayName("create: invalid data is rejected with field details")
    void invalidDataRejected() throws Exception {
        for (String badSlug : List.of("AB-Upper", "ab", "-leading", "trailing-", "double--dash", "has space", "x".repeat(64))) {
            mvc.perform(post("/api/v1/tenants").with(manager()).contentType(MediaType.APPLICATION_JSON)
                    .content(body(Map.of("name", "X", "slug", badSlug, "ownerContactEmail", "a@b.co"))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.details[*].field", hasItem("slug")));
        }
        mvc.perform(post("/api/v1/tenants").with(manager()).contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("name", "   ", "slug", slug(), "ownerContactEmail", "not-an-email"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details[*].field", hasItem("name")))
                .andExpect(jsonPath("$.details[*].field", hasItem("ownerContactEmail")));
    }

    @Test
    @DisplayName("create: reserved slug is rejected")
    void reservedSlugRejected() throws Exception {
        mvc.perform(post("/api/v1/tenants").with(manager()).contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("name", "X", "slug", "admin", "ownerContactEmail", "a@b.co"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details[*].field", hasItem("slug")));
    }

    @Test
    @DisplayName("create: client cannot choose tenantId, status or audit fields (mass assignment)")
    void clientCannotSetServerFields() throws Exception {
        for (String field : List.of("tenantId", "status", "createdBy", "version", "createdAt")) {
            mvc.perform(post("/api/v1/tenants").with(manager()).contentType(MediaType.APPLICATION_JSON)
                    .content(body(Map.of("name", "X", "slug", slug(), "ownerContactEmail", "a@b.co",
                            field, field.equals("status") ? "ACTIVE" : UUID.randomUUID().toString()))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST_BODY"));
        }
    }

    @Test
    @DisplayName("create: malformed JSON and wrong content type are handled in the error contract")
    void malformedRequests() throws Exception {
        mvc.perform(post("/api/v1/tenants").with(manager()).contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST_BODY"));
        mvc.perform(post("/api/v1/tenants").with(manager()).contentType(MediaType.TEXT_PLAIN).content("hi"))
                .andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    // ---------- get ----------

    @Test
    @DisplayName("get: returns tenant with ETag; unknown id is 404; malformed id is 400")
    void getTenant() throws Exception {
        JsonNode t = created(slug());
        mvc.perform(get("/api/v1/tenants/" + t.get("tenantId").asText()).with(reader()))
                .andExpect(status().isOk()).andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.slug").value(t.get("slug").asText()));
        mvc.perform(get("/api/v1/tenants/" + UUID.randomUUID()).with(reader()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TENANT_NOT_FOUND"));
        mvc.perform(get("/api/v1/tenants/not-a-uuid").with(reader()))
                .andExpect(status().isBadRequest());
    }

    // ---------- lifecycle ----------

    @Test
    @DisplayName("lifecycle: PENDING -> ACTIVE -> SUSPENDED -> ACTIVE -> CLOSED, each change audited with from/to/reason")
    void fullLifecycleIsAudited() throws Exception {
        JsonNode t = created(slug());
        String id = t.get("tenantId").asText();

        t = read(changeStatus(t, "ACTIVE", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE")));
        t = read(changeStatus(t, "SUSPENDED", "Payment overdue").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUSPENDED")));
        t = read(changeStatus(t, "ACTIVE", null).andExpect(status().isOk()));
        t = read(changeStatus(t, "CLOSED", "Contract ended").andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedTransitions", hasSize(0))));

        assertThat(auditCount(id, "TENANT_STATUS_CHANGED", "SUCCESS")).isEqualTo(4);
        Map<String, Object> suspended = DB.adminJdbc().queryForMap(
                "SELECT actor_user_id::text AS actor, details_json->>'from' AS f, details_json->>'to' AS t, "
                        + "details_json->>'reason' AS r FROM governance.audit_logs "
                        + "WHERE tenant_id = ?::uuid AND details_json->>'to' = 'SUSPENDED'", id);
        assertThat(suspended).containsEntry("actor", ADMIN.toString()).containsEntry("f", "ACTIVE")
                .containsEntry("r", "Payment overdue");
        assertThat(t.get("status").asText()).isEqualTo("CLOSED");
    }

    @Test
    @DisplayName("lifecycle: a CLOSED tenant can never be reactivated (409) and the attempt is audited")
    void closedCannotBeReactivated() throws Exception {
        JsonNode t = created(slug());
        String id = t.get("tenantId").asText();
        t = read(changeStatus(t, "CLOSED", "Abandoned onboarding").andExpect(status().isOk()));

        for (String target : List.of("ACTIVE", "SUSPENDED", "PENDING")) {
            changeStatus(t, target, "try again").andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("INVALID_TENANT_TRANSITION"));
        }
        assertThat(jdbc.queryForObject("SELECT status FROM platform.tenants WHERE tenant_id = ?::uuid", String.class, id))
                .isEqualTo("CLOSED");
        assertThat(auditCount(id, "TENANT_STATUS_CHANGE_REJECTED", "FAILURE")).isEqualTo(3);
    }

    @Test
    @DisplayName("lifecycle: other invalid transitions are rejected (PENDING->SUSPENDED, ACTIVE->PENDING, same state)")
    void otherInvalidTransitions() throws Exception {
        JsonNode t = created(slug());
        changeStatus(t, "SUSPENDED", "x").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_TENANT_TRANSITION"));
        changeStatus(t, "PENDING", null).andExpect(status().isConflict());
        t = read(changeStatus(t, "ACTIVE", null).andExpect(status().isOk()));
        changeStatus(t, "PENDING", null).andExpect(status().isConflict());
        changeStatus(t, "ACTIVE", null).andExpect(status().isConflict());
    }

    @Test
    @DisplayName("lifecycle: reason is required for SUSPENDED and CLOSED")
    void reasonRequired() throws Exception {
        JsonNode t = created(slug());
        t = read(changeStatus(t, "ACTIVE", null).andExpect(status().isOk()));
        changeStatus(t, "SUSPENDED", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details[*].field", hasItem("reason")));
        changeStatus(t, "SUSPENDED", "   ").andExpect(status().isBadRequest());
        changeStatus(t, "CLOSED", null).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("lifecycle: unknown status value and missing status are 400")
    void invalidStatusValue() throws Exception {
        JsonNode t = created(slug());
        mvc.perform(patch("/api/v1/tenants/" + t.get("tenantId").asText() + "/status").with(manager())
                .header("If-Match", "\"0\"").contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"DELETED\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/v1/tenants/" + t.get("tenantId").asText() + "/status").with(manager())
                .header("If-Match", "\"0\"").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[*].field", hasItem("status")));
    }

    @Test
    @DisplayName("concurrency: missing If-Match is 428, malformed is 400, stale version is 409 and changes nothing")
    void optimisticLocking() throws Exception {
        JsonNode t = created(slug());
        String id = t.get("tenantId").asText();
        changeStatus(t, "ACTIVE", null, null).andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.code").value("IF_MATCH_REQUIRED"));
        changeStatus(t, "ACTIVE", null, "garbage").andExpect(status().isBadRequest());

        JsonNode afterFirst = read(changeStatus(t, "ACTIVE", null).andExpect(status().isOk()));
        assertThat(afterFirst.get("version").asLong()).isGreaterThan(t.get("version").asLong());

        // second caller still holds the old version
        changeStatus(t, "SUSPENDED", "stale writer").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TENANT_VERSION_CONFLICT"));
        assertThat(jdbc.queryForObject("SELECT status FROM platform.tenants WHERE tenant_id = ?::uuid", String.class, id))
                .isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("atomicity: if the audit write fails, the status change is rolled back")
    void statusChangeRollsBackWhenAuditFails() throws Exception {
        JsonNode t = created(slug());
        String id = t.get("tenantId").asText();
        // Real failure injected in the database (a trigger owned by the schema owner), not a mock:
        // the audit INSERT raises, so the status UPDATE in the same transaction must roll back.
        adminSql("CREATE OR REPLACE FUNCTION governance.it_fail_audit() RETURNS trigger LANGUAGE plpgsql AS $$ "
                + "BEGIN RAISE EXCEPTION 'audit store down'; END $$",
                "CREATE TRIGGER it_fail_audit BEFORE INSERT ON governance.audit_logs FOR EACH ROW "
                        + "WHEN (NEW.action = 'TENANT_STATUS_CHANGED') EXECUTE FUNCTION governance.it_fail_audit()");
        try {
            changeStatus(t, "ACTIVE", null).andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                    .andExpect(jsonPath("$.message", not(org.hamcrest.Matchers.containsString("audit store down"))));
        } finally {
            adminSql("DROP TRIGGER IF EXISTS it_fail_audit ON governance.audit_logs",
                    "DROP FUNCTION IF EXISTS governance.it_fail_audit()");
        }
        assertThat(jdbc.queryForObject("SELECT status FROM platform.tenants WHERE tenant_id = ?::uuid", String.class, id))
                .isEqualTo("PENDING");
    }

    // ---------- update ----------

    @Test
    @DisplayName("update: name/description/owner contact change, version advances, audit holds field names only")
    void updateDetails() throws Exception {
        JsonNode t = created(slug());
        String id = t.get("tenantId").asText();
        mvc.perform(patch("/api/v1/tenants/" + id).with(manager()).header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("name", "Renamed Corp", "ownerContactEmail", "New.Owner@Example.com"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Renamed Corp"))
                .andExpect(jsonPath("$.ownerContactEmail").value("new.owner@example.com"))
                .andExpect(jsonPath("$.slug").value(t.get("slug").asText()))
                .andExpect(jsonPath("$.version").value(1));

        String details = DB.adminJdbc().queryForObject("SELECT details_json::text FROM governance.audit_logs "
                + "WHERE tenant_id = ?::uuid AND action = 'TENANT_UPDATED'", String.class, id);
        assertThat(details).contains("name").contains("ownerContactEmail").doesNotContain("example.com");
    }

    @Test
    @DisplayName("update: slug is immutable and tenant id cannot be changed")
    void slugIsImmutable() throws Exception {
        JsonNode t = created(slug());
        String id = t.get("tenantId").asText();
        mvc.perform(patch("/api/v1/tenants/" + id).with(manager()).header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON).content("{\"slug\":\"new-slug-value\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/v1/tenants/" + id).with(manager()).header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON).content("{\"tenantId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT slug FROM platform.tenants WHERE tenant_id = ?::uuid", String.class, id))
                .isEqualTo(t.get("slug").asText());
    }

    @Test
    @DisplayName("update: empty body, blank name and closed tenants are rejected; unknown id is 404")
    void updateRejections() throws Exception {
        JsonNode t = created(slug());
        String id = t.get("tenantId").asText();
        mvc.perform(patch("/api/v1/tenants/" + id).with(manager()).header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        mvc.perform(patch("/api/v1/tenants/" + id).with(manager()).header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"   \"}")).andExpect(status().isBadRequest());
        mvc.perform(patch("/api/v1/tenants/" + UUID.randomUUID()).with(manager()).header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}")).andExpect(status().isNotFound());

        JsonNode closed = read(changeStatus(t, "CLOSED", "done").andExpect(status().isOk()));
        mvc.perform(patch("/api/v1/tenants/" + id).with(manager())
                .header("If-Match", "\"" + closed.get("version").asLong() + "\"")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Zombie\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TENANT_CLOSED"));
    }

    // ---------- list / search / filter ----------

    @Test
    @DisplayName("list: pagination, status filter, search and sorting")
    void listSearchFilterPaginate() throws Exception {
        String prefix = "lst" + UUID.randomUUID().toString().substring(0, 6);
        for (int i = 1; i <= 5; i++) {
            created(prefix + "-" + i);
        }
        JsonNode second = created(prefix + "-active");
        changeStatus(second, "ACTIVE", null).andExpect(status().isOk());

        mvc.perform(get("/api/v1/tenants").with(reader()).param("q", prefix).param("size", "4").param("page", "0")
                        .param("sort", "slug,asc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(4)))
                .andExpect(jsonPath("$.totalElements").value(6))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.items[0].slug").value(prefix + "-1"));
        mvc.perform(get("/api/v1/tenants").with(reader()).param("q", prefix).param("size", "4").param("page", "1")
                        .param("sort", "slug,asc"))
                .andExpect(jsonPath("$.items", hasSize(2)));

        mvc.perform(get("/api/v1/tenants").with(reader()).param("q", prefix).param("status", "ACTIVE"))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[*].status", everyItem(is("ACTIVE"))));
        mvc.perform(get("/api/v1/tenants").with(reader()).param("q", prefix.toUpperCase()))
                .andExpect(jsonPath("$.totalElements").value(6)); // case-insensitive
        mvc.perform(get("/api/v1/tenants").with(reader()).param("q", "zzz-no-such-" + prefix))
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    @DisplayName("list: LIKE wildcards in the search text are literal, not patterns")
    void searchWildcardsAreLiteral() throws Exception {
        created(slug());
        mvc.perform(get("/api/v1/tenants").with(reader()).param("q", "%"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(get("/api/v1/tenants").with(reader()).param("q", "_"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    @DisplayName("list: invalid paging, sort, status and date parameters are 400")
    void listParameterValidation() throws Exception {
        mvc.perform(get("/api/v1/tenants").with(reader()).param("size", "101")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/tenants").with(reader()).param("page", "-1")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/tenants").with(reader()).param("sort", "ownerContactEmail,asc"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/tenants").with(reader()).param("status", "DELETED")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/tenants").with(reader()).param("createdFrom", "yesterday")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/tenants").with(reader()).param("sort", "name;DROP TABLE platform.tenants"))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM platform.tenants", Long.class)).isNotNull();
    }

    @Test
    @DisplayName("list: created-date range filter")
    void dateRangeFilter() throws Exception {
        String prefix = "dt" + UUID.randomUUID().toString().substring(0, 6);
        created(prefix + "-one");
        mvc.perform(get("/api/v1/tenants").with(reader()).param("q", prefix)
                        .param("createdFrom", "2000-01-01T00:00:00Z").param("createdTo", "2999-01-01T00:00:00Z"))
                .andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/v1/tenants").with(reader()).param("q", prefix)
                        .param("createdFrom", "2999-01-01T00:00:00Z"))
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    // ---------- error hygiene ----------

    @Test
    @DisplayName("errors never leak stack traces or SQL details")
    void noInternalsInErrors() throws Exception {
        String out = mvc.perform(post("/api/v1/tenants").with(manager()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"x\",\"slug\":\"" + slug() + "\",\"ownerContactEmail\":\"a@b.co\",\"status\":1}"))
                .andReturn().getResponse().getContentAsString();
        assertThat(out).doesNotContain("Exception").doesNotContain("at com.").doesNotContain("SQL");
        mvc.perform(get("/api/v1/does-not-exist").with(manager()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    @DisplayName("health probe is public; other actuator endpoints are not exposed")
    void actuatorExposure() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/actuator/env")).andExpect(status().isUnauthorized());
    }
}
