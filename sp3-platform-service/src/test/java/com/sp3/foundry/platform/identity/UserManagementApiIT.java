package com.sp3.foundry.platform.identity;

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
import com.sp3.foundry.platform.identity.password.PasswordService;
import com.sp3.foundry.platform.testsupport.TestDatabase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
 * End-to-end tests of EPIC-02 slice 3b against a real PostgreSQL database and the real token pipeline: tenant user,
 * role and invitation management, owner rules, cross-tenant isolation, immediate effect of deactivation, the platform
 * administrator's owner invitation and operator management, and the "last owner / last administrator" races.
 */
@SpringBootTest
@AutoConfigureMockMvc
class UserManagementApiIT {

    private static final TestDatabase DB = TestDatabase.create();
    private static final KeyPair KEY = generateKey();
    private static final Path INVITES = newInviteDir();
    private static final String PASSWORD = "Correct-horse-battery-1";

    private static KeyPair generateKey() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Path newInviteDir() {
        try {
            return Files.createTempDirectory("sp3-invitations-it");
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
        r.add("sp3.identity.local-invitation-dir", INVITES::toString);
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

    private static long adminCount(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(DB.jdbcUrl(), DB.adminUser(), DB.adminPassword());
             Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static String uniq() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    @BeforeEach
    void seedPlatformUser() throws Exception {
        if (adminCount("SELECT count(*) FROM identity.users WHERE user_type = 'PLATFORM'") == 0) {
            createUser("seed-" + uniq() + "@example.test", "PLATFORM", "ACTIVE", PASSWORD);
        }
    }

    private UUID createUser(String email, String type, String status, String password) {
        UUID id = UUID.randomUUID();
        String hash = password == null ? null : passwords.hash(password);
        jdbc.update("INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES (?, ?, 'Test', ?, ?, ?)",
                id, email, type, status, hash);
        return id;
    }

    private UUID anyPlatformUser() {
        return jdbc.queryForObject("SELECT user_id FROM identity.users WHERE user_type = 'PLATFORM' ORDER BY created_at LIMIT 1", UUID.class);
    }

    private UUID createTenant(String status, String ownerContactEmail) {
        UUID id = UUID.randomUUID();
        String slug = "t" + uniq();
        jdbc.update("INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES (?, ?, ?, ?, ?, ?)",
                id, "Tenant " + slug, slug, ownerContactEmail, anyPlatformUser(), anyPlatformUser());
        if (!"PENDING".equals(status)) {
            jdbc.update("UPDATE platform.tenants SET status = 'ACTIVE' WHERE tenant_id = ?", id);
            if (!"ACTIVE".equals(status)) {
                jdbc.update("UPDATE platform.tenants SET status = ? WHERE tenant_id = ?", status, id);
            }
        }
        return id;
    }

    private void membership(UUID tenant, UUID user, String membershipStatus, String roleCode) throws Exception {
        admin("INSERT INTO identity.tenant_users (tenant_id, user_id, status) VALUES ('" + tenant + "', '" + user + "', '" + membershipStatus + "')");
        admin("INSERT INTO identity.user_roles (tenant_id, user_id, role_id) SELECT '" + tenant + "', '" + user
                + "', role_id FROM identity.roles WHERE code = '" + roleCode + "'");
    }

    private User tenantUser(UUID tenant, String role) throws Exception {
        String email = role.toLowerCase().replace('_', '-') + "-" + uniq() + "@example.test";
        UUID id = createUser(email, "TENANT", "ACTIVE", PASSWORD);
        membership(tenant, id, "ACTIVE", role);
        return new User(id, email);
    }

    private Org org() throws Exception {
        UUID tenant = createTenant("ACTIVE", "contact-" + uniq() + "@example.test");
        return new Org(tenant, tenantUser(tenant, "TENANT_OWNER"), tenantUser(tenant, "TENANT_ADMIN"),
                tenantUser(tenant, "TENANT_MEMBER"), tenantUser(tenant, "TENANT_REVIEWER"));
    }

    private User platformAdmin() throws Exception {
        String email = "platform-" + uniq() + "@example.test";
        UUID id = createUser(email, "PLATFORM", "ACTIVE", PASSWORD);
        admin("INSERT INTO identity.platform_user_roles (user_id, role_id) SELECT '" + id + "', role_id FROM identity.roles WHERE code = 'PLATFORM_ADMIN'");
        return new User(id, email);
    }

    // ---- HTTP helpers -------------------------------------------------------------------------------------------------

    private ResultActions login(String email, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", email, "password", password))));
    }

    private String tok(User user) throws Exception {
        return json.readTree(login(user.email(), PASSWORD).andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
                .get("accessToken").asText();
    }

    private ResultActions getAs(String token, String path) throws Exception {
        return mvc.perform(get(path).header("Authorization", "Bearer " + token));
    }

    private ResultActions sendAs(MockHttpServletRequestBuilder request, String token, Object body) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    private ResultActions postAs(String token, String path) throws Exception {
        return mvc.perform(post(path).header("Authorization", "Bearer " + token));
    }

    private ResultActions setStatus(String token, String usersPath, UUID user, String status) throws Exception {
        return sendAs(patch(usersPath + "/" + user), token, Map.of("status", status));
    }

    private ResultActions setRoles(String token, UUID user, String... roles) throws Exception {
        return sendAs(put("/api/v1/users/" + user + "/roles"), token, Map.of("roles", List.of(roles)));
    }

    private ResultActions invite(String token, String email, String... roles) throws Exception {
        return sendAs(post("/api/v1/users"), token, Map.of("email", email, "displayName", "Invitee", "roles", List.of(roles)));
    }

    private JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private String inviteToken(String email) throws Exception {
        UUID invitation = jdbc.queryForObject("SELECT i.invitation_id FROM identity.invitations i JOIN identity.users u ON u.user_id = i.user_id "
                + "WHERE u.email = ? AND i.status = 'PENDING'", UUID.class, email);
        for (String line : Files.readAllLines(INVITES.resolve("invitation-" + invitation + ".txt"))) {
            if (line.startsWith("Link: ")) {
                return line.substring(line.indexOf("token=") + "token=".length());
            }
        }
        throw new IllegalStateException("No link found for " + email);
    }

    private ResultActions accept(String token) throws Exception {
        return mvc.perform(post("/api/v1/auth/invitations/accept").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("token", token, "password", PASSWORD))));
    }

    private static String stripVolatile(String body) {
        return body.replaceAll("\"traceId\":\"[^\"]*\"", "\"traceId\":\"-\"");
    }

    private String tenantStatus(UUID tenant) {
        return jdbc.queryForObject("SELECT status FROM platform.tenants WHERE tenant_id = ?", String.class, tenant);
    }

    // ---- end-to-end onboarding -------------------------------------------------------------------------------------------

    @Test
    @DisplayName("onboarding: platform admin invites the owner, owner accepts (tenant becomes ACTIVE), owner invites a member who signs in")
    void onboardingEndToEnd() throws Exception {
        String platformToken = tok(platformAdmin());
        String ownerEmail = "owner-" + uniq() + "@example.test";
        UUID tenant = createTenant("PENDING", ownerEmail);

        String body = sendAs(post("/api/v1/tenants/" + tenant + "/owner-invitation"), platformToken, Map.of("displayName", "Olivia Owner"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.roles[0]").value("TENANT_OWNER"))
                .andExpect(jsonPath("$.user.status").value("INVITED"))
                .andExpect(jsonPath("$.invitation.deliveryStatus").value("WRITTEN_TO_LOCAL_FILE"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("token").doesNotContain("http");
        assertThat(tenantStatus(tenant)).isEqualTo("PENDING");

        accept(inviteToken(ownerEmail)).andExpect(status().isNoContent());
        assertThat(tenantStatus(tenant)).isEqualTo("ACTIVE");
        User owner = new User(null, ownerEmail);
        String ownerToken = tok(owner);

        String memberEmail = "member-" + uniq() + "@example.test";
        String created = invite(ownerToken, memberEmail, "TENANT_MEMBER").andExpect(status().isCreated())
                .andExpect(header().exists("Location")).andExpect(jsonPath("$.user.status").value("INVITED"))
                .andReturn().getResponse().getContentAsString();
        assertThat(created).doesNotContain("token").doesNotContain("http");
        accept(inviteToken(memberEmail)).andExpect(status().isNoContent());
        String memberToken = tok(new User(null, memberEmail));
        getAs(memberToken, "/api/v1/users").andExpect(status().isForbidden());
        getAs(ownerToken, "/api/v1/users").andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2));
    }

    // ---- permissions ----------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("permissions: members and reviewers hold no user-management permission; admins and owners do; platform admins and anonymous callers are refused")
    void permissionMatrix() throws Exception {
        Org org = org();
        UUID target = org.member().id();
        for (User plain : List.of(org.member(), org.reviewer())) {
            String t = tok(plain);
            getAs(t, "/api/v1/users").andExpect(status().isForbidden());
            getAs(t, "/api/v1/users/" + target).andExpect(status().isForbidden());
            getAs(t, "/api/v1/roles").andExpect(status().isForbidden());
            invite(t, "x-" + uniq() + "@example.test", "TENANT_MEMBER").andExpect(status().isForbidden());
            setStatus(t, "/api/v1/users", target, "DEACTIVATED").andExpect(status().isForbidden());
            setRoles(t, target, "TENANT_ADMIN").andExpect(status().isForbidden());
            postAs(t, "/api/v1/users/" + target + "/invitation").andExpect(status().isForbidden());
        }
        for (User manager : List.of(org.admin(), org.owner())) {
            String t = tok(manager);
            getAs(t, "/api/v1/users").andExpect(status().isOk());
            getAs(t, "/api/v1/roles").andExpect(status().isOk());
            invite(t, "ok-" + uniq() + "@example.test", "TENANT_MEMBER").andExpect(status().isCreated());
        }
        String platformToken = tok(platformAdmin());
        getAs(platformToken, "/api/v1/users").andExpect(status().isForbidden());
        getAs(platformToken, "/api/v1/roles").andExpect(status().isForbidden());
        invite(platformToken, "p-" + uniq() + "@example.test", "TENANT_MEMBER").andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/users")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/users").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("roles: the catalogue lists the four tenant roles with their permissions")
    void rolesCatalogue() throws Exception {
        Org org = org();
        JsonNode roles = read(getAs(tok(org.owner()), "/api/v1/roles").andExpect(status().isOk()));
        assertThat(roles).hasSize(4);
        Map<String, List<String>> byCode = new java.util.HashMap<>();
        roles.forEach(r -> {
            List<String> permissions = new ArrayList<>();
            r.get("permissions").forEach(p -> permissions.add(p.asText()));
            byCode.put(r.get("code").asText(), permissions);
        });
        assertThat(byCode.keySet()).containsExactlyInAnyOrder("TENANT_OWNER", "TENANT_ADMIN", "TENANT_MEMBER", "TENANT_REVIEWER");
        assertThat(byCode.get("TENANT_OWNER")).contains("TENANT_USER_MANAGE", "TENANT_USER_READ", "TENANT_ROLE_READ");
        // since EPIC-04 (V15) members and reviewers may read knowledge bases; since EPIC-08 (V25) they may use assistants
        assertThat(byCode.get("TENANT_MEMBER")).containsExactlyInAnyOrder("TENANT_KB_READ", "TENANT_DOC_READ", "TENANT_ASSISTANT_USE");
        assertThat(byCode.get("TENANT_REVIEWER")).containsExactlyInAnyOrder("TENANT_KB_READ", "TENANT_DOC_READ", "TENANT_ASSISTANT_USE");
    }

    // ---- isolation ------------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("isolation: a tenant owner sees only their own users and cannot read or change another tenant's users")
    void crossTenantIsolation() throws Exception {
        Org a = org();
        Org b = org();
        String ownerA = tok(a.owner());

        JsonNode list = read(getAs(ownerA, "/api/v1/users?size=100").andExpect(status().isOk()));
        Set<String> emails = new HashSet<>();
        list.get("items").forEach(i -> emails.add(i.get("email").asText()));
        assertThat(emails).containsExactlyInAnyOrder(a.owner().email(), a.admin().email(), a.member().email(), a.reviewer().email());

        String unknown = stripVolatile(getAs(ownerA, "/api/v1/users/" + UUID.randomUUID()).andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString());
        String foreign = stripVolatile(getAs(ownerA, "/api/v1/users/" + b.member().id()).andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString());
        assertThat(foreign).isEqualTo(unknown).contains("USER_NOT_FOUND");

        setStatus(ownerA, "/api/v1/users", b.member().id(), "DEACTIVATED").andExpect(status().isNotFound());
        setRoles(ownerA, b.member().id(), "TENANT_ADMIN").andExpect(status().isNotFound());
        postAs(ownerA, "/api/v1/users/" + b.member().id() + "/invitation").andExpect(status().isNotFound());

        JsonNode untouched = read(getAs(tok(b.owner()), "/api/v1/users/" + b.member().id()).andExpect(status().isOk()));
        assertThat(untouched.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(untouched.get("roles")).hasSize(1);
        assertThat(untouched.get("roles").get(0).asText()).isEqualTo("TENANT_MEMBER");
    }

    // ---- owner rules ----------------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("owner rules: only an owner can grant, remove or touch the owner role; nobody changes their own roles or status")
    void ownerRules() throws Exception {
        Org org = org();
        String adminToken = tok(org.admin());
        setRoles(adminToken, org.member().id(), "TENANT_OWNER").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OWNER_REQUIRED"));
        invite(adminToken, "o-" + uniq() + "@example.test", "TENANT_OWNER").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OWNER_REQUIRED"));
        setRoles(adminToken, org.owner().id(), "TENANT_MEMBER").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OWNER_REQUIRED"));
        setStatus(adminToken, "/api/v1/users", org.owner().id(), "DEACTIVATED").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OWNER_REQUIRED"));
        postAs(adminToken, "/api/v1/users/" + org.owner().id() + "/invitation").andExpect(status().isForbidden());
        setRoles(adminToken, org.admin().id(), "TENANT_MEMBER").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CANNOT_CHANGE_OWN_ROLES"));
        setStatus(adminToken, "/api/v1/users", org.admin().id(), "DEACTIVATED").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CANNOT_CHANGE_OWN_STATUS"));
        // an admin may manage the non-owner roles
        setRoles(adminToken, org.member().id(), "TENANT_REVIEWER", "TENANT_MEMBER").andExpect(status().isOk())
                .andExpect(jsonPath("$.roles.length()").value(2));

        String ownerToken = tok(org.owner());
        setRoles(ownerToken, org.member().id(), "TENANT_OWNER").andExpect(status().isOk()).andExpect(jsonPath("$.roles[0]").value("TENANT_OWNER"));
        setRoles(ownerToken, org.owner().id(), "TENANT_ADMIN").andExpect(status().isConflict());
        setRoles(ownerToken, org.member().id(), "TENANT_ADMIN").andExpect(status().isOk());
        assertThat(adminCount("SELECT count(*) FROM identity.user_roles ur JOIN identity.roles r ON r.role_id = ur.role_id WHERE ur.tenant_id = '"
                + org.tenant() + "' AND r.code = 'TENANT_OWNER'")).isEqualTo(1);
    }

    @Test
    @DisplayName("roles: empty, unknown and platform role codes are rejected")
    void roleValidation() throws Exception {
        Org org = org();
        String ownerToken = tok(org.owner());
        sendAs(put("/api/v1/users/" + org.member().id() + "/roles"), ownerToken, Map.of("roles", List.of())).andExpect(status().isBadRequest());
        setRoles(ownerToken, org.member().id(), "NO_SUCH_ROLE").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        setRoles(ownerToken, org.member().id(), "PLATFORM_ADMIN").andExpect(status().isBadRequest());
        invite(ownerToken, "v-" + uniq() + "@example.test", "PLATFORM_ADMIN").andExpect(status().isBadRequest());
        sendAs(post("/api/v1/users"), ownerToken, Map.of("email", "not-an-email", "displayName", "X", "roles", List.of("TENANT_MEMBER"))).andExpect(status().isBadRequest());
        sendAs(post("/api/v1/users"), ownerToken, Map.of("email", "u-" + uniq() + "@example.test", "displayName", "X", "roles", List.of("TENANT_MEMBER"), "tenantId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest());
        assertThat(read(getAs(ownerToken, "/api/v1/users/" + org.member().id())).get("roles").get(0).asText()).isEqualTo("TENANT_MEMBER");
    }

    @Test
    @DisplayName("duplicates: an e-mail can be invited once, regardless of letter case")
    void duplicateEmails() throws Exception {
        Org org = org();
        String ownerToken = tok(org.owner());
        String email = "dup-" + uniq() + "@example.test";
        invite(ownerToken, email, "TENANT_MEMBER").andExpect(status().isCreated());
        invite(ownerToken, email.toUpperCase(), "TENANT_MEMBER").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("USER_ALREADY_EXISTS"));
        invite(ownerToken, org.member().email(), "TENANT_MEMBER").andExpect(status().isConflict());
        assertThat(adminCount("SELECT count(*) FROM identity.users WHERE email = '" + email + "'")).isEqualTo(1);
    }

    // ---- status ------------------------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("deactivation: ends access and refresh immediately, blocks sign-in, and can be reversed")
    void deactivationEndsAccess() throws Exception {
        Org org = org();
        String adminToken = tok(org.admin());
        ResultActions memberLogin = login(org.member().email(), PASSWORD).andExpect(status().isOk());
        String memberToken = json.readTree(memberLogin.andReturn().getResponse().getContentAsString()).get("accessToken").asText();
        String cookieHeader = memberLogin.andReturn().getResponse().getHeader("Set-Cookie");
        String refreshSecret = cookieHeader.substring(cookieHeader.indexOf("sp3_refresh=") + 12, cookieHeader.indexOf(';'));
        getAs(memberToken, "/api/v1/auth/me").andExpect(status().isOk());

        setStatus(adminToken, "/api/v1/users", org.member().id(), "DEACTIVATED").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DEACTIVATED"));
        getAs(memberToken, "/api/v1/auth/me").andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/refresh").cookie(new jakarta.servlet.http.Cookie("sp3_refresh", refreshSecret))
                .header("X-Requested-With", "XMLHttpRequest")).andExpect(status().isUnauthorized());
        login(org.member().email(), PASSWORD).andExpect(status().isUnauthorized());
        setRoles(adminToken, org.member().id(), "TENANT_REVIEWER").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("USER_DEACTIVATED"));
        setStatus(adminToken, "/api/v1/users", org.member().id(), "DEACTIVATED").andExpect(status().isOk());

        setStatus(adminToken, "/api/v1/users", org.member().id(), "ACTIVE").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        login(org.member().email(), PASSWORD).andExpect(status().isOk());
        assertThat(DB.adminJdbc().queryForObject("SELECT count(*) FROM governance.audit_logs WHERE tenant_id = ? AND action IN ('USER_DEACTIVATED', 'USER_REACTIVATED')", Long.class, org.tenant())).isEqualTo(2);
    }

    // ---- invitations ----------------------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("invitations: only the newest link works; accepted users cannot be re-invited; a deactivated invitee is re-invited, not reactivated")
    void invitationLifecycle() throws Exception {
        Org org = org();
        String ownerToken = tok(org.owner());
        String email = "new-" + uniq() + "@example.test";
        UUID id = UUID.fromString(read(invite(ownerToken, email, "TENANT_REVIEWER").andExpect(status().isCreated())).get("user").get("userId").asText());

        String first = inviteToken(email);
        postAs(ownerToken, "/api/v1/users/" + id + "/invitation").andExpect(status().isOk()).andExpect(jsonPath("$.invitation.deliveryStatus").value("WRITTEN_TO_LOCAL_FILE"));
        String second = inviteToken(email);
        assertThat(second).isNotEqualTo(first);
        accept(first).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVITATION_INVALID"));
        accept(second).andExpect(status().isNoContent());
        postAs(ownerToken, "/api/v1/users/" + id + "/invitation").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVITATION_NOT_APPLICABLE"));

        String other = "late-" + uniq() + "@example.test";
        UUID otherId = UUID.fromString(read(invite(ownerToken, other, "TENANT_MEMBER").andExpect(status().isCreated())).get("user").get("userId").asText());
        String stale = inviteToken(other);
        setStatus(ownerToken, "/api/v1/users", otherId, "DEACTIVATED").andExpect(status().isOk());
        accept(stale).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVITATION_INVALID"));
        setStatus(ownerToken, "/api/v1/users", otherId, "ACTIVE").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("USER_NOT_ACCEPTED"));
        postAs(ownerToken, "/api/v1/users/" + otherId + "/invitation").andExpect(status().isOk()).andExpect(jsonPath("$.user.status").value("INVITED"));
        accept(inviteToken(other)).andExpect(status().isNoContent());
        login(other, PASSWORD).andExpect(status().isOk());
    }

    // ---- listing -----------------------------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("listing: paging, status filter and search work, wildcards are literal, bad parameters are rejected, no credential is ever returned")
    void listing() throws Exception {
        Org org = org();
        String ownerToken = tok(org.owner());
        String pending = "pending-" + uniq() + "@example.test";
        invite(ownerToken, pending, "TENANT_MEMBER").andExpect(status().isCreated());

        getAs(ownerToken, "/api/v1/users?size=2&page=0").andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2)).andExpect(jsonPath("$.totalElements").value(5)).andExpect(jsonPath("$.totalPages").value(3));
        getAs(ownerToken, "/api/v1/users?size=2&page=2").andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1));
        getAs(ownerToken, "/api/v1/users?status=INVITED").andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].email").value(pending)).andExpect(jsonPath("$.items[0].invitationExpiresAt").exists());
        getAs(ownerToken, "/api/v1/users?q=" + pending.substring(0, 12)).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));
        getAs(ownerToken, "/api/v1/users?q=%25").andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        getAs(ownerToken, "/api/v1/users?size=101").andExpect(status().isBadRequest());
        getAs(ownerToken, "/api/v1/users?size=0").andExpect(status().isBadRequest());
        getAs(ownerToken, "/api/v1/users?page=-1").andExpect(status().isBadRequest());
        getAs(ownerToken, "/api/v1/users?status=BOGUS").andExpect(status().isBadRequest());
        String body = getAs(ownerToken, "/api/v1/users?size=100").andReturn().getResponse().getContentAsString();
        assertThat(body.toLowerCase()).doesNotContain("password").doesNotContain("argon").doesNotContain("hash");
    }

    // ---- platform administrator ----------------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("owner invitation: refused for tenant admins, active owners, suspended/closed tenants and unknown tenants; re-sending replaces the old link")
    void ownerInvitationRules() throws Exception {
        String platformToken = tok(platformAdmin());
        Org org = org();
        Map<String, String> name = Map.of("displayName", "Olivia Owner");
        sendAs(post("/api/v1/tenants/" + org.tenant() + "/owner-invitation"), tok(org.admin()), name).andExpect(status().isForbidden());
        sendAs(post("/api/v1/tenants/" + org.tenant() + "/owner-invitation"), tok(org.owner()), name).andExpect(status().isForbidden());
        sendAs(post("/api/v1/tenants/" + org.tenant() + "/owner-invitation"), platformToken, name).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OWNER_ALREADY_ACTIVE"));
        sendAs(post("/api/v1/tenants/" + UUID.randomUUID() + "/owner-invitation"), platformToken, name).andExpect(status().isNotFound());
        for (String state : List.of("SUSPENDED", "CLOSED")) {
            UUID tenant = createTenant(state, "own-" + uniq() + "@example.test");
            sendAs(post("/api/v1/tenants/" + tenant + "/owner-invitation"), platformToken, name).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TENANT_NOT_INVITABLE"));
        }

        String email = "own-" + uniq() + "@example.test";
        UUID pending = createTenant("PENDING", email);
        sendAs(post("/api/v1/tenants/" + pending + "/owner-invitation"), platformToken, name).andExpect(status().isOk());
        String first = inviteToken(email);
        sendAs(post("/api/v1/tenants/" + pending + "/owner-invitation"), platformToken, name).andExpect(status().isOk());
        String second = inviteToken(email);
        accept(first).andExpect(status().isBadRequest());
        accept(second).andExpect(status().isNoContent());
        assertThat(tenantStatus(pending)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("owner invitation: a changed owner contact supersedes the earlier unaccepted invitation; an existing platform user's e-mail is refused")
    void ownerInvitationSupersedes() throws Exception {
        User platform = platformAdmin();
        String platformToken = tok(platform);
        Map<String, String> name = Map.of("displayName", "Owner");
        String oldEmail = "old-" + uniq() + "@example.test";
        String newEmail = "new-" + uniq() + "@example.test";
        UUID tenant = createTenant("PENDING", oldEmail);
        sendAs(post("/api/v1/tenants/" + tenant + "/owner-invitation"), platformToken, name).andExpect(status().isOk());
        String oldToken = inviteToken(oldEmail);
        admin("UPDATE platform.tenants SET owner_contact_email = '" + newEmail + "' WHERE tenant_id = '" + tenant + "'");
        sendAs(post("/api/v1/tenants/" + tenant + "/owner-invitation"), platformToken, name).andExpect(status().isOk());
        accept(oldToken).andExpect(status().isBadRequest());
        accept(inviteToken(newEmail)).andExpect(status().isNoContent());
        assertThat(tenantStatus(tenant)).isEqualTo("ACTIVE");

        UUID clash = createTenant("PENDING", platform.email());
        sendAs(post("/api/v1/tenants/" + clash + "/owner-invitation"), platformToken, name).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("USER_ALREADY_EXISTS"));
    }

    @Test
    @DisplayName("platform: a platform admin can list a tenant's users; nobody else can")
    void platformListsTenantUsers() throws Exception {
        Org org = org();
        String platformToken = tok(platformAdmin());
        getAs(platformToken, "/api/v1/tenants/" + org.tenant() + "/users").andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.items[0].roles").isArray());
        getAs(platformToken, "/api/v1/tenants/" + UUID.randomUUID() + "/users").andExpect(status().isNotFound());
        getAs(tok(org.owner()), "/api/v1/tenants/" + org.tenant() + "/users").andExpect(status().isForbidden());
        getAs(tok(org.admin()), "/api/v1/tenants/" + org.tenant() + "/users").andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("platform operators: invite, accept, list, deactivate, reactivate and re-invite; tenant users are refused")
    void platformOperators() throws Exception {
        User first = platformAdmin();
        String firstToken = tok(first);
        String email = "operator-" + uniq() + "@example.test";
        UUID id = UUID.fromString(read(sendAs(post("/api/v1/platform/users"), firstToken, Map.of("email", email, "displayName", "Second Operator"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.user.roles[0]").value("PLATFORM_ADMIN"))).get("user").get("userId").asText());
        sendAs(post("/api/v1/platform/users"), firstToken, Map.of("email", email.toUpperCase(), "displayName", "Dup")).andExpect(status().isConflict());

        postAs(firstToken, "/api/v1/platform/users/" + id + "/invitation").andExpect(status().isOk());
        accept(inviteToken(email)).andExpect(status().isNoContent());
        postAs(firstToken, "/api/v1/platform/users/" + id + "/invitation").andExpect(status().isConflict());
        String secondToken = tok(new User(id, email));
        getAs(secondToken, "/api/v1/platform/users?status=ACTIVE&size=100").andExpect(status().isOk());

        setStatus(firstToken, "/api/v1/platform/users", first.id(), "DEACTIVATED").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CANNOT_CHANGE_OWN_STATUS"));
        setStatus(secondToken, "/api/v1/platform/users", first.id(), "DEACTIVATED").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DEACTIVATED"));
        getAs(firstToken, "/api/v1/platform/users").andExpect(status().isUnauthorized());
        setStatus(secondToken, "/api/v1/platform/users", first.id(), "ACTIVE").andExpect(status().isOk());
        getAs(tok(first), "/api/v1/platform/users").andExpect(status().isOk());

        String pendingEmail = "pending-op-" + uniq() + "@example.test";
        UUID pendingId = UUID.fromString(read(sendAs(post("/api/v1/platform/users"), secondToken, Map.of("email", pendingEmail, "displayName", "Pending"))
                .andExpect(status().isCreated())).get("user").get("userId").asText());
        setStatus(secondToken, "/api/v1/platform/users", pendingId, "DEACTIVATED").andExpect(status().isOk());
        setStatus(secondToken, "/api/v1/platform/users", pendingId, "ACTIVE").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("USER_NOT_ACCEPTED"));

        Org org = org();
        getAs(tok(org.owner()), "/api/v1/platform/users").andExpect(status().isForbidden());
        sendAs(post("/api/v1/platform/users"), tok(org.owner()), Map.of("email", "z-" + uniq() + "@example.test", "displayName", "Z")).andExpect(status().isForbidden());
    }

    // ---- races ----------------------------------------------------------------------------------------------------------------------------------

    private List<Integer> race(Callable<Integer> a, Callable<Integer> b) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<Integer> fa = pool.submit(() -> { go.await(); return a.call(); });
            Future<Integer> fb = pool.submit(() -> { go.await(); return b.call(); });
            go.countDown();
            return List.of(fa.get(), fb.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("race: two owners deactivating each other at the same moment never leave the tenant without an active owner")
    void lastOwnerSurvivesMutualDeactivation() throws Exception {
        Org org = org();
        User second = tenantUser(org.tenant(), "TENANT_OWNER");
        String t1 = tok(org.owner());
        String t2 = tok(second);
        List<Integer> results = race(
                () -> setStatus(t1, "/api/v1/users", second.id(), "DEACTIVATED").andReturn().getResponse().getStatus(),
                () -> setStatus(t2, "/api/v1/users", org.owner().id(), "DEACTIVATED").andReturn().getResponse().getStatus());
        assertThat(results).containsOnlyOnce(200);
        assertThat(results).allMatch(s -> s == 200 || s == 401 || s == 403 || s == 409);
        assertThat(adminCount("SELECT count(*) FROM identity.tenant_users tu JOIN identity.user_roles ur ON ur.tenant_id = tu.tenant_id AND ur.user_id = tu.user_id "
                + "JOIN identity.roles r ON r.role_id = ur.role_id WHERE tu.tenant_id = '" + org.tenant() + "' AND tu.status = 'ACTIVE' AND r.code = 'TENANT_OWNER'")).isEqualTo(1);
    }

    @Test
    @DisplayName("race: two platform administrators deactivating each other at the same moment never leave zero active administrators")
    void lastPlatformAdminSurvivesMutualDeactivation() throws Exception {
        admin("UPDATE identity.users SET status = 'DEACTIVATED' WHERE user_type = 'PLATFORM'");
        User a = platformAdmin();
        User b = platformAdmin();
        String ta = tok(a);
        String tb = tok(b);
        List<Integer> results = race(
                () -> setStatus(ta, "/api/v1/platform/users", b.id(), "DEACTIVATED").andReturn().getResponse().getStatus(),
                () -> setStatus(tb, "/api/v1/platform/users", a.id(), "DEACTIVATED").andReturn().getResponse().getStatus());
        assertThat(results).containsOnlyOnce(200);
        assertThat(results).allMatch(s -> s == 200 || s == 401 || s == 403 || s == 409);
        assertThat(adminCount("SELECT count(*) FROM identity.users u JOIN identity.platform_user_roles pur ON pur.user_id = u.user_id "
                + "WHERE u.status = 'ACTIVE'")).isEqualTo(1);
    }

    // ---- audit -------------------------------------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("audit: management actions are recorded without e-mail addresses, passwords or tokens")
    void auditTrail() throws Exception {
        Org org = org();
        String ownerToken = tok(org.owner());
        String email = "audit-" + uniq() + "@example.test";
        UUID id = UUID.fromString(read(invite(ownerToken, email, "TENANT_MEMBER").andExpect(status().isCreated())).get("user").get("userId").asText());
        setRoles(ownerToken, id, "TENANT_REVIEWER").andExpect(status().isOk());
        postAs(ownerToken, "/api/v1/users/" + id + "/invitation").andExpect(status().isOk());
        setStatus(ownerToken, "/api/v1/users", id, "DEACTIVATED").andExpect(status().isOk());

        List<String> actions = DB.adminJdbc().queryForList("SELECT action FROM governance.audit_logs WHERE tenant_id = ? AND resource_id = ? ORDER BY created_at, audit_id",
                String.class, org.tenant(), id.toString());
        assertThat(actions).containsSubsequence("USER_INVITED", "ROLES_CHANGED", "INVITATION_RESENT", "USER_DEACTIVATED");
        List<String> details = DB.adminJdbc().queryForList("SELECT coalesce(details_json::text, '') FROM governance.audit_logs WHERE tenant_id = ?", String.class, org.tenant());
        assertThat(String.join("\n", details).toLowerCase()).doesNotContain("@").doesNotContain("password").doesNotContain("token").doesNotContain("http");
    }
}
