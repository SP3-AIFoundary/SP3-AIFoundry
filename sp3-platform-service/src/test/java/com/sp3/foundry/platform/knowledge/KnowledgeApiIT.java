package com.sp3.foundry.platform.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sp3.foundry.platform.identity.password.PasswordService;
import com.sp3.foundry.platform.testsupport.TestDatabase;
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
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * End-to-end tests of the EPIC-04 knowledge-base API against a real PostgreSQL database and the real token pipeline:
 * the permission matrix of all five roles, name rules, versions (If-Match), archive and restore, filters and paging,
 * tenant isolation including guessed ids and request values, the immediate effect of losing a role or the tenant
 * becoming inactive, and the audit trail.
 */
@SpringBootTest
@AutoConfigureMockMvc
class KnowledgeApiIT {

    private static final TestDatabase DB = TestDatabase.create();
    private static final KeyPair KEY = generateKey();
    private static final String PASSWORD = "Correct-horse-battery-1";
    private static final String BASE = "/api/v1/knowledge-bases";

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

    private ResultActions send(MockHttpServletRequestBuilder request, String token, String ifMatch, Object body) throws Exception {
        MockHttpServletRequestBuilder b = request.header("Authorization", "Bearer " + token);
        if (body != null) {
            b = b.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        if (ifMatch != null) {
            b = b.header("If-Match", ifMatch);
        }
        return mvc.perform(b);
    }

    private ResultActions create(String token, String name, String description) throws Exception {
        return send(post(BASE), token, null, map("name", name, "description", description));
    }

    private JsonNode created(String token, String name) throws Exception {
        return read(create(token, name, null).andExpect(status().isCreated()));
    }

    /** Sends the search text as a real parameter: a "%" typed into a URL template would be encoded a second time. */
    private ResultActions search(String token, String text, String status) throws Exception {
        return mvc.perform(get(BASE).param("q", text).param("status", status).param("size", "100")
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk());
    }

    private ResultActions patchKb(String token, JsonNode kb, String ifMatch, Object body) throws Exception {
        return send(patch(BASE + "/" + kb.get("knowledgeBaseId").asText()), token, ifMatch, body);
    }

    private ResultActions action(String token, JsonNode kb, String verb, String ifMatch) throws Exception {
        return send(post(BASE + "/" + kb.get("knowledgeBaseId").asText() + "/" + verb), token, ifMatch, null);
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

    private static String stripVolatile(String body) {
        return body.replaceAll("\"traceId\":\"[^\"]*\"", "\"traceId\":\"-\"");
    }

    private List<String> names(JsonNode page) {
        List<String> names = new ArrayList<>();
        page.get("items").forEach(i -> names.add(i.get("name").asText()));
        return names;
    }

    // ---- permissions ----------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("permissions: all four tenant roles read; only owners and admins change; platform administrators and anonymous callers are refused")
    void permissionMatrix() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        JsonNode kb = created(owner, "Permission fixture " + uniq());
        String id = kb.get("knowledgeBaseId").asText();

        mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
        mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}")).andExpect(status().isUnauthorized());

        for (User reader : new User[] {org.owner(), org.admin(), org.member(), org.reviewer()}) {
            String t = tok(reader);
            getAs(t, BASE).andExpect(status().isOk());
            getAs(t, BASE + "/" + id).andExpect(status().isOk());
        }
        for (User writer : new User[] {org.member(), org.reviewer()}) {
            String t = tok(writer);
            create(t, "Refused " + uniq(), null).andExpect(status().isForbidden());
            patchKb(t, kb, etagOf(kb), map("name", "Renamed")).andExpect(status().isForbidden());
            action(t, kb, "archive", etagOf(kb)).andExpect(status().isForbidden());
            action(t, kb, "restore", etagOf(kb)).andExpect(status().isForbidden());
        }
        create(tok(org.admin()), "Admin may create " + uniq(), null).andExpect(status().isCreated());

        String platform = tok(platformAdmin());
        getAs(platform, BASE).andExpect(status().isForbidden());
        getAs(platform, BASE + "/" + id).andExpect(status().isForbidden());
        create(platform, "Platform refused " + uniq(), null).andExpect(status().isForbidden());

        // nothing the refused callers tried changed the knowledge base
        assertThat(read(getAs(owner, BASE + "/" + id).andExpect(status().isOk())).get("version").asLong()).isZero();
    }

    // ---- create and read -----------------------------------------------------------------------------------------------

    @Test
    @DisplayName("create: returns 201 with Location, ETag and the cleaned fields; the base can be read back and appears in the list")
    void createAndRead() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String name = "  Product handbook " + uniq() + "  ";
        ResultActions result = create(owner, name, "  Everything about the product.  ")
                .andExpect(status().isCreated()).andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.description").value("Everything about the product."))
                .andExpect(jsonPath("$.archivedAt").doesNotExist());
        JsonNode kb = read(result);
        assertThat(kb.get("name").asText()).isEqualTo(name.strip());
        String id = kb.get("knowledgeBaseId").asText();
        result.andExpect(header().string("Location", BASE + "/" + id));

        getAs(tok(org.reviewer()), BASE + "/" + id).andExpect(status().isOk()).andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.name").value(name.strip()));
        assertThat(names(read(getAs(owner, BASE).andExpect(status().isOk())))).contains(name.strip());

        // no description is stored as none
        assertThat(created(owner, "No description " + uniq()).get("description").isNull()).isTrue();
    }

    @Test
    @DisplayName("name rules: blank, too long and control characters are 400 on the name field; names are unique per tenant ignoring case and Unicode form, archived names stay reserved, other tenants are independent")
    void nameRules() throws Exception {
        Org org = org();
        Org other = org();
        String owner = tok(org.owner());

        create(owner, "   ", null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details[0].field").value("name"));
        create(owner, null, null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("name"));
        create(owner, "x".repeat(201), null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("name"));
        create(owner, "bad\tname", null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("name"));
        create(owner, "ok " + uniq(), "d".repeat(2001)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("description"));
        created(owner, "y".repeat(200));
        send(post(BASE), owner, null, null).andExpect(status().isBadRequest());

        String unique = "Policies " + uniq();
        JsonNode first = created(owner, unique);
        create(owner, unique, null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KB_NAME_CONFLICT"));
        create(owner, unique.toUpperCase(), null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KB_NAME_CONFLICT"));
        create(owner, "  " + unique + "  ", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KB_NAME_CONFLICT"));

        String composed = "Caf\u00e9 " + uniq();
        created(owner, composed);
        create(owner, composed.replace("\u00e9", "e\u0301"), null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KB_NAME_CONFLICT"));

        action(owner, first, "archive", etagOf(first)).andExpect(status().isOk());
        create(owner, unique, null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KB_NAME_CONFLICT"));

        create(tok(other.owner()), unique, null).andExpect(status().isCreated());
    }

    // ---- changes and versions --------------------------------------------------------------------------------------------

    @Test
    @DisplayName("update: If-Match is required, malformed and stale values are refused, a change raises the version, a no-change request does not, an empty description clears it, renaming onto another base's name is 409")
    void updateAndVersions() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String suffix = uniq();
        JsonNode kb = read(create(owner, "Original " + suffix, "First description").andExpect(status().isCreated()));
        JsonNode other = created(owner, "Other " + suffix);

        patchKb(owner, kb, null, map("name", "Renamed " + suffix)).andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.code").value("IF_MATCH_REQUIRED"));
        patchKb(owner, kb, "0", map("name", "Renamed " + suffix)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IF_MATCH"));
        patchKb(owner, kb, "\"5\"", map("name", "Renamed " + suffix)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KB_VERSION_CONFLICT"));
        patchKb(owner, kb, etagOf(kb), map("name", "")).andExpect(status().isBadRequest());

        JsonNode renamed = read(patchKb(tok(org.admin()), kb, etagOf(kb), map("name", "Renamed " + suffix))
                .andExpect(status().isOk()).andExpect(header().string("ETag", "\"1\"")));
        assertThat(renamed.get("name").asText()).isEqualTo("Renamed " + suffix);
        assertThat(renamed.get("description").asText()).isEqualTo("First description");

        // the first version is now stale
        patchKb(owner, kb, etagOf(kb), map("name", "Again " + suffix)).andExpect(status().isConflict());

        // nothing to change: no new version
        JsonNode same = read(patchKb(owner, renamed, etagOf(renamed), map("name", "Renamed " + suffix)).andExpect(status().isOk()));
        assertThat(same.get("version").asLong()).isEqualTo(1);

        // only the case of the own name changes: allowed
        JsonNode recased = read(patchKb(owner, same, etagOf(same), map("name", "RENAMED " + suffix)).andExpect(status().isOk()));
        assertThat(recased.get("name").asText()).isEqualTo("RENAMED " + suffix);
        assertThat(recased.get("version").asLong()).isEqualTo(2);

        JsonNode cleared = read(patchKb(owner, recased, etagOf(recased), map("description", "")).andExpect(status().isOk()));
        assertThat(cleared.get("description").isNull()).isTrue();
        assertThat(cleared.get("name").asText()).isEqualTo("RENAMED " + suffix);

        patchKb(owner, cleared, etagOf(cleared), map("name", other.get("name").asText().toLowerCase()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KB_NAME_CONFLICT"));
        assertThat(read(getAs(owner, BASE + "/" + kb.get("knowledgeBaseId").asText()).andExpect(status().isOk())).get("version").asLong()).isEqualTo(cleared.get("version").asLong());
    }

    @Test
    @DisplayName("archive and restore: reversible and never a delete; archived bases leave the default list, cannot be edited, and keep their data")
    void archiveAndRestore() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String name = "Lifecycle " + uniq();
        JsonNode kb = read(create(owner, name, "Keep me").andExpect(status().isCreated()));
        String id = kb.get("knowledgeBaseId").asText();

        action(owner, kb, "archive", null).andExpect(status().isPreconditionRequired());
        action(owner, kb, "archive", "\"9\"").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KB_VERSION_CONFLICT"));
        action(owner, kb, "restore", etagOf(kb)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KB_NOT_ARCHIVED"));

        JsonNode archived = read(action(tok(org.admin()), kb, "archive", etagOf(kb)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ARCHIVED")).andExpect(jsonPath("$.version").value(1)));
        assertThat(archived.get("archivedAt").isNull()).isFalse();

        assertThat(names(read(getAs(owner, BASE).andExpect(status().isOk())))).doesNotContain(name);
        assertThat(names(read(getAs(owner, BASE + "?status=ARCHIVED").andExpect(status().isOk())))).contains(name);
        assertThat(names(read(getAs(owner, BASE + "?status=ALL").andExpect(status().isOk())))).contains(name);
        getAs(tok(org.member()), BASE + "/" + id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ARCHIVED"));

        patchKb(owner, archived, etagOf(archived), map("name", "Cannot " + uniq())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KB_ARCHIVED"));
        patchKb(owner, archived, etagOf(archived), map("description", "Cannot")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KB_ARCHIVED"));
        action(owner, archived, "archive", etagOf(archived)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KB_ALREADY_ARCHIVED"));

        JsonNode restored = read(action(owner, archived, "restore", etagOf(archived)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.version").value(2)));
        assertThat(restored.get("archivedAt").isNull()).isTrue();
        assertThat(restored.get("name").asText()).isEqualTo(name);
        assertThat(restored.get("description").asText()).isEqualTo("Keep me");
        assertThat(names(read(getAs(owner, BASE).andExpect(status().isOk())))).contains(name);
        patchKb(owner, restored, etagOf(restored), map("description", "Editable again")).andExpect(status().isOk());

        assertThat(adminRows("SELECT count(*) FROM knowledge.knowledge_bases WHERE kb_id = '" + id + "'")).containsExactly("1");
    }

    // ---- list ----------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("list: sorted by name ignoring case, search is case-insensitive and treats % and _ literally, paging, and invalid parameters are 400")
    void listFiltersAndPaging() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String tag = uniq();
        created(owner, "bravo " + tag);
        created(owner, "Alpha " + tag);
        created(owner, "charlie " + tag);
        created(owner, "100% sure " + tag);

        assertThat(names(read(getAs(owner, BASE + "?size=100").andExpect(status().isOk()))))
                .containsExactly("100% sure " + tag, "Alpha " + tag, "bravo " + tag, "charlie " + tag);
        assertThat(names(read(search(owner, "ALPHA", "ACTIVE")))).containsExactly("Alpha " + tag);
        assertThat(names(read(search(owner, "100%", "ACTIVE")))).containsExactly("100% sure " + tag);
        assertThat(names(read(search(owner, "%", "ACTIVE")))).containsExactly("100% sure " + tag);
        assertThat(names(read(search(owner, "_", "ACTIVE")))).isEmpty();

        JsonNode first = read(getAs(owner, BASE + "?size=3&page=0").andExpect(status().isOk()));
        JsonNode second = read(getAs(owner, BASE + "?size=3&page=1").andExpect(status().isOk()));
        assertThat(first.get("totalElements").asLong()).isEqualTo(4);
        assertThat(first.get("totalPages").asInt()).isEqualTo(2);
        assertThat(names(first)).hasSize(3);
        assertThat(names(second)).containsExactly("charlie " + tag);

        getAs(owner, BASE + "?size=0").andExpect(status().isBadRequest());
        getAs(owner, BASE + "?size=101").andExpect(status().isBadRequest());
        getAs(owner, BASE + "?page=-1").andExpect(status().isBadRequest());
        getAs(owner, BASE + "?status=DELETED").andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("status"));
        getAs(owner, BASE + "?q=" + "q".repeat(101)).andExpect(status().isBadRequest());
    }

    // ---- isolation -----------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("isolation: another tenant's base looks exactly like an unknown id for read and every change, is never listed or found by search, and request values cannot select a tenant")
    void tenantIsolation() throws Exception {
        Org a = org();
        Org b = org();
        String ownerA = tok(a.owner());
        String ownerB = tok(b.owner());
        String secret = "Tenant A only " + uniq();
        JsonNode kbA = created(ownerA, secret);
        String idA = kbA.get("knowledgeBaseId").asText();
        created(ownerB, "Tenant B base " + uniq());

        String unknown = stripVolatile(getAs(ownerB, BASE + "/" + UUID.randomUUID()).andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString());
        String foreign = stripVolatile(getAs(ownerB, BASE + "/" + idA).andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString());
        assertThat(foreign).isEqualTo(unknown).contains("KB_NOT_FOUND");
        assertThat(foreign).doesNotContain(secret);

        patchKb(ownerB, kbA, etagOf(kbA), map("name", "Hijacked")).andExpect(status().isNotFound());
        action(ownerB, kbA, "archive", etagOf(kbA)).andExpect(status().isNotFound());
        action(ownerB, kbA, "restore", etagOf(kbA)).andExpect(status().isNotFound());

        assertThat(names(read(getAs(ownerB, BASE + "?status=ALL&size=100").andExpect(status().isOk())))).doesNotContain(secret);
        assertThat(names(read(search(ownerB, "Tenant A", "ALL")))).isEmpty();
        // a tenant chosen by the caller is ignored: only the token's tenant counts
        assertThat(names(read(mvc.perform(get(BASE + "?size=100&tenantId=" + a.tenant()).header("X-Tenant-Id", a.tenant().toString())
                .header("Authorization", "Bearer " + ownerB)).andExpect(status().isOk())))).doesNotContain(secret);

        JsonNode untouched = read(getAs(ownerA, BASE + "/" + idA).andExpect(status().isOk()));
        assertThat(untouched.get("name").asText()).isEqualTo(secret);
        assertThat(untouched.get("version").asLong()).isZero();
        assertThat(untouched.get("status").asText()).isEqualTo("ACTIVE");
    }

    // ---- losing access ----------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("access changes apply at once: an admin demoted to member keeps reading but can no longer change anything with the same token")
    void lostRole() throws Exception {
        Org org = org();
        String adminToken = tok(org.admin());
        JsonNode kb = created(adminToken, "Before demotion " + uniq());

        admin("DELETE FROM identity.user_roles WHERE tenant_id = '" + org.tenant() + "' AND user_id = '" + org.admin().id() + "'",
                "INSERT INTO identity.user_roles (tenant_id, user_id, role_id) SELECT '" + org.tenant() + "', '" + org.admin().id()
                        + "', role_id FROM identity.roles WHERE code = 'TENANT_MEMBER'");

        getAs(adminToken, BASE).andExpect(status().isOk());
        create(adminToken, "After demotion " + uniq(), null).andExpect(status().isForbidden());
        action(adminToken, kb, "archive", etagOf(kb)).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("tenant status: when the tenant is no longer active nothing can be created, changed, archived or read with a token issued earlier")
    void inactiveTenant() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        JsonNode kb = created(owner, "Before suspension " + uniq());

        admin("UPDATE platform.tenants SET status = 'SUSPENDED' WHERE tenant_id = '" + org.tenant() + "'");
        create(owner, "While suspended " + uniq(), null).andExpect(status().is4xxClientError());
        patchKb(owner, kb, etagOf(kb), map("name", "Changed while suspended")).andExpect(status().is4xxClientError());
        action(owner, kb, "archive", etagOf(kb)).andExpect(status().is4xxClientError());
        assertThat(adminRows("SELECT name || '|' || status || '|' || version FROM knowledge.knowledge_bases WHERE tenant_id = '" + org.tenant() + "'"))
                .containsExactly(kb.get("name").asText() + "|ACTIVE|0");

        admin("UPDATE platform.tenants SET status = 'CLOSED' WHERE tenant_id = '" + org.tenant() + "'");
        getAs(owner, BASE).andExpect(status().is4xxClientError());
        getAs(owner, BASE + "/" + kb.get("knowledgeBaseId").asText()).andExpect(status().is4xxClientError());
    }

    // ---- audit ------------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("audit: create, update, archive and restore are recorded with tenant, actor and resource but never the name or description; no-change and refused requests record nothing")
    void audit() throws Exception {
        Org org = org();
        String owner = tok(org.owner());
        String name = "Confidential plan " + uniq();
        JsonNode kb = read(create(owner, name, "Sensitive description text").andExpect(status().isCreated()));
        String id = kb.get("knowledgeBaseId").asText();

        JsonNode renamed = read(patchKb(owner, kb, etagOf(kb), map("name", name + " v2")).andExpect(status().isOk()));
        patchKb(owner, renamed, etagOf(renamed), map("name", name + " v2")).andExpect(status().isOk()); // no change
        create(owner, name + " v2", null).andExpect(status().isConflict()); // refused
        patchKb(owner, renamed, "\"0\"", map("name", "Stale")).andExpect(status().isConflict()); // refused
        JsonNode archived = read(action(owner, renamed, "archive", etagOf(renamed)).andExpect(status().isOk()));
        action(owner, archived, "restore", etagOf(archived)).andExpect(status().isOk());

        assertThat(adminRows("SELECT action FROM governance.audit_logs WHERE resource_id = '" + id + "' ORDER BY created_at, audit_id"))
                .containsExactly("KB_CREATED", "KB_UPDATED", "KB_ARCHIVED", "KB_RESTORED");
        assertThat(adminRows("SELECT count(*) FROM governance.audit_logs WHERE resource_id = '" + id + "' AND tenant_id = '" + org.tenant()
                + "' AND actor_user_id = '" + org.owner().id() + "' AND resource_type = 'KNOWLEDGE_BASE' AND outcome = 'SUCCESS'")).containsExactly("4");
        String details = adminRows("SELECT string_agg(details_json::text, ' ') FROM governance.audit_logs WHERE resource_id = '" + id + "'").get(0);
        assertThat(details).contains("name").doesNotContain("Confidential").doesNotContain("Sensitive");
    }
}
