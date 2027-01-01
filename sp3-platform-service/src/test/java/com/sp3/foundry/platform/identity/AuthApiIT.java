package com.sp3.foundry.platform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sp3.foundry.platform.identity.bootstrap.BootstrapAdminRunner;
import com.sp3.foundry.platform.identity.password.PasswordService;
import com.sp3.foundry.platform.testsupport.TestDatabase;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * End-to-end tests of EPIC-02 authentication against a real PostgreSQL database and the real token pipeline
 * (no mocked security): sign-in, lockout, token attacks, refresh rotation and reuse detection, revocation effects,
 * mandatory password change, invitation acceptance and the interaction with the EPIC-01 tenant API.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AuthApiIT {

    private static final TestDatabase DB = TestDatabase.create();
    private static final KeyPair KEY = generateKey();
    private static final String PASSWORD = "Correct-horse-battery-1";
    private static final String BOOTSTRAP_EMAIL = "root@example.test";
    private static final String BOOTSTRAP_INITIAL = "Initial-bootstrap-pass-1";
    private static final String BOOTSTRAP_NEW = "Changed-bootstrap-pass-2";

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
        r.add("SP3_BOOTSTRAP_ADMIN_EMAIL", () -> BOOTSTRAP_EMAIL);
        r.add("SP3_BOOTSTRAP_ADMIN_PASSWORD", () -> BOOTSTRAP_INITIAL);
        r.add("sp3.identity.max-failed-logins", () -> "3");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordService passwords;
    @Autowired BootstrapAdminRunner bootstrap;

    // ---- helpers -----------------------------------------------------------------------------------------------

    private static void admin(String... statements) throws Exception {
        try (Connection c = DriverManager.getConnection(DB.jdbcUrl(), DB.adminUser(), DB.adminPassword());
             Statement st = c.createStatement()) {
            for (String sql : statements) {
                st.execute(sql);
            }
        }
    }

    private static String adminString(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(DB.jdbcUrl(), DB.adminUser(), DB.adminPassword());
             Statement st = c.createStatement(); java.sql.ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static String uniq() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private UUID platformUserId() {
        return jdbc.queryForObject("SELECT user_id FROM identity.users WHERE user_type = 'PLATFORM' ORDER BY created_at LIMIT 1", UUID.class);
    }

    private UUID createUser(String email, String type, String status, String password) throws Exception {
        UUID id = UUID.randomUUID();
        String hash = password == null ? null : passwords.hash(password);
        jdbc.update("INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES (?, ?, 'Test', ?, ?, ?)",
                id, email, type, status, hash);
        return id;
    }

    private UUID createTenant(String status) {
        UUID id = UUID.randomUUID();
        String slug = "t" + uniq();
        jdbc.update("INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES (?, ?, ?, 'o@example.test', ?, ?)",
                id, "Tenant " + slug, slug, platformUserId(), platformUserId());
        if (!"PENDING".equals(status)) {
            jdbc.update("UPDATE platform.tenants SET status = 'ACTIVE' WHERE tenant_id = ?", id);
            if (!"ACTIVE".equals(status)) {
                jdbc.update("UPDATE platform.tenants SET status = ? WHERE tenant_id = ?", status, id);
            }
        }
        return id;
    }

    /** Fixture rows are written as the schema owner: row-level security applies to the application role only. */
    private void member(UUID tenant, UUID user, String membershipStatus, String roleCode) throws Exception {
        admin("INSERT INTO identity.tenant_users (tenant_id, user_id, status) VALUES ('" + tenant + "', '" + user + "', '" + membershipStatus + "')");
        if (roleCode != null) {
            admin("INSERT INTO identity.user_roles (tenant_id, user_id, role_id) SELECT '" + tenant + "', '" + user
                    + "', role_id FROM identity.roles WHERE code = '" + roleCode + "'");
        }
    }

    private ResultActions login(String email, String password, UUID tenant) throws Exception {
        Map<String, Object> body = tenant == null ? Map.of("email", email, "password", password)
                : Map.of("email", email, "password", password, "tenantId", tenant.toString());
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private String token(ResultActions login) throws Exception {
        return json.readTree(login.andReturn().getResponse().getContentAsString()).get("accessToken").asText();
    }

    private static String refreshCookie(ResultActions login) {
        String header = login.andReturn().getResponse().getHeader("Set-Cookie");
        assertThat(header).as("Set-Cookie header").isNotNull();
        int start = header.indexOf("sp3_refresh=") + "sp3_refresh=".length();
        return header.substring(start, header.indexOf(';', start));
    }

    private ResultActions refresh(String cookie, boolean withHeader) throws Exception {
        var req = post("/api/v1/auth/refresh").cookie(new jakarta.servlet.http.Cookie("sp3_refresh", cookie));
        if (withHeader) {
            req = req.header("X-Requested-With", "XMLHttpRequest");
        }
        return mvc.perform(req);
    }

    private ResultActions me(String token) throws Exception {
        return mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token));
    }

    private String platformAdminToken() throws Exception {
        ResultActions changed = login(BOOTSTRAP_EMAIL, BOOTSTRAP_NEW, null);
        if (changed.andReturn().getResponse().getStatus() == 200) {
            return token(changed);
        }
        String initial = token(login(BOOTSTRAP_EMAIL, BOOTSTRAP_INITIAL, null));
        mvc.perform(post("/api/v1/auth/change-password").header("Authorization", "Bearer " + initial)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("currentPassword", BOOTSTRAP_INITIAL, "newPassword", BOOTSTRAP_NEW))))
                .andExpect(status().isNoContent());
        return token(login(BOOTSTRAP_EMAIL, BOOTSTRAP_NEW, null));
    }

    private String forge(RSAPrivateKey key, String subject, String tenant, Instant expiry, String use) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer("sp3-platform-service").subject(subject)
                .issueTime(Date.from(Instant.now().minusSeconds(5))).expirationTime(Date.from(expiry))
                .jwtID(UUID.randomUUID().toString()).claim("token_use", use);
        if (tenant != null) {
            claims.claim("tid", tenant);
        }
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private UUID owner(UUID tenant, String email) throws Exception {
        UUID id = createUser(email, "TENANT", "ACTIVE", PASSWORD);
        member(tenant, id, "ACTIVE", "TENANT_OWNER");
        return id;
    }

    private static String stripVolatile(String body) {
        return body.replaceAll("\"traceId\":\"[^\"]*\"", "\"traceId\":\"-\"");
    }

    // ---- sign-in ----------------------------------------------------------------------------------------------

    @Test
    @DisplayName("login: tenant owner gets a bearer token and a Secure, HttpOnly, SameSite=Strict refresh cookie scoped to the auth path")
    void loginSucceeds() throws Exception {
        UUID tenant = createTenant("ACTIVE");
        String email = "owner-" + uniq() + "@example.test";
        owner(tenant, email);
        ResultActions result = login(email.toUpperCase(), PASSWORD, null);
        result.andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(900))
                .andExpect(jsonPath("$.mustChangePassword").value(false))
                .andExpect(jsonPath("$.user.tenantId").value(tenant.toString()))
                .andExpect(jsonPath("$.user.roles[0]").value("TENANT_OWNER"))
                .andExpect(jsonPath("$.user.permissions[?(@ == 'TENANT_USER_MANAGE')]").exists());
        MockHttpServletResponse response = result.andReturn().getResponse();
        assertThat(response.getHeader("Set-Cookie")).contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/api/v1/auth");
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(response.getContentAsString()).doesNotContain("passwordHash").doesNotContain("argon2").doesNotContain("refresh");
    }

    @Test
    @DisplayName("login: wrong password and unknown e-mail are indistinguishable")
    void credentialFailuresAreIndistinguishable() throws Exception {
        UUID tenant = createTenant("ACTIVE");
        String email = "owner-" + uniq() + "@example.test";
        owner(tenant, email);
        String wrong = stripVolatile(login(email, "Wrong-password-123", null).andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString());
        String unknown = stripVolatile(login("nobody-" + uniq() + "@example.test", "Wrong-password-123", null)
                .andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString());
        assertThat(wrong).isEqualTo(unknown).contains("INVALID_CREDENTIALS");
    }

    @Test
    @DisplayName("login: the account locks after repeated failures, even for the right password, and recovers after the lockout")
    void lockout() throws Exception {
        UUID tenant = createTenant("ACTIVE");
        String email = "lock-" + uniq() + "@example.test";
        UUID id = owner(tenant, email);
        for (int i = 0; i < 3; i++) {
            login(email, "Wrong-password-123", null).andExpect(status().isUnauthorized());
        }
        login(email, PASSWORD, null).andExpect(status().isUnauthorized());
        assertThat(DB.adminJdbc().queryForObject("SELECT count(*) FROM governance.audit_logs WHERE action = 'ACCOUNT_LOCKED' AND actor_user_id = ?", Long.class, id)).isEqualTo(1);
        admin("UPDATE identity.users SET locked_until = now() - interval '1 minute' WHERE user_id = '" + id + "'");
        login(email, PASSWORD, null).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT failed_login_count FROM identity.users WHERE user_id = ?", Integer.class, id)).isZero();
    }

    @Test
    @DisplayName("login: deactivated, invited and tenant-less users cannot sign in")
    void inactiveAccountsCannotSignIn() throws Exception {
        UUID tenant = createTenant("ACTIVE");
        String deactivated = "off-" + uniq() + "@example.test";
        UUID id = owner(tenant, deactivated);
        admin("UPDATE identity.users SET status = 'DEACTIVATED' WHERE user_id = '" + id + "'");
        login(deactivated, PASSWORD, null).andExpect(status().isUnauthorized());

        String invited = "inv-" + uniq() + "@example.test";
        createUser(invited, "TENANT", "INVITED", null);
        login(invited, PASSWORD, null).andExpect(status().isUnauthorized());

        String homeless = "home-" + uniq() + "@example.test";
        createUser(homeless, "TENANT", "ACTIVE", PASSWORD);
        login(homeless, PASSWORD, null).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("login: a user in several tenants must choose, and can only choose a tenant they belong to")
    void multiTenantSelection() throws Exception {
        UUID a = createTenant("ACTIVE");
        UUID b = createTenant("ACTIVE");
        UUID other = createTenant("ACTIVE");
        String email = "multi-" + uniq() + "@example.test";
        UUID id = owner(a, email);
        member(b, id, "ACTIVE", "TENANT_ADMIN");
        login(email, PASSWORD, null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TENANT_SELECTION_REQUIRED"));
        login(email, PASSWORD, b).andExpect(status().isOk()).andExpect(jsonPath("$.user.tenantId").value(b.toString()))
                .andExpect(jsonPath("$.user.roles[0]").value("TENANT_ADMIN"));
        login(email, PASSWORD, other).andExpect(status().isUnauthorized());
    }

    // ---- token attacks and live revocation ------------------------------------------------------------------------

    @Test
    @DisplayName("tokens: tampered, foreign-signed, expired, unsigned, wrong-purpose and wrong-tenant tokens are all rejected")
    void tokenAttacks() throws Exception {
        UUID tenant = createTenant("ACTIVE");
        UUID otherTenant = createTenant("ACTIVE");
        String email = "tok-" + uniq() + "@example.test";
        UUID id = owner(tenant, email);
        String good = token(login(email, PASSWORD, null));
        me(good).andExpect(status().isOk());

        String[] parts = good.split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]));
        String tamperedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.replace(id.toString(), UUID.randomUUID().toString()).getBytes());
        me(parts[0] + "." + tamperedPayload + "." + parts[2]).andExpect(status().isUnauthorized());

        RSAPrivateKey mine = (RSAPrivateKey) KEY.getPrivate();
        RSAPrivateKey foreign = (RSAPrivateKey) generateKey().getPrivate();
        me(forge(foreign, id.toString(), tenant.toString(), Instant.now().plusSeconds(600), "access")).andExpect(status().isUnauthorized());
        me(forge(mine, id.toString(), tenant.toString(), Instant.now().minusSeconds(60), "access")).andExpect(status().isUnauthorized());
        me(forge(mine, id.toString(), tenant.toString(), Instant.now().plusSeconds(600), "refresh")).andExpect(status().isUnauthorized());
        me(forge(mine, id.toString(), otherTenant.toString(), Instant.now().plusSeconds(600), "access")).andExpect(status().isUnauthorized());
        me(forge(mine, id.toString(), null, Instant.now().plusSeconds(600), "access")).andExpect(status().isUnauthorized());
        String unsigned = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"alg\":\"none\"}".getBytes()) + "." + parts[1] + ".";
        me(unsigned).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/me")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("revocation: role changes, membership removal, tenant suspension and deactivation affect an already-issued token immediately")
    void changesTakeEffectImmediately() throws Exception {
        UUID tenant = createTenant("ACTIVE");
        String email = "live-" + uniq() + "@example.test";
        UUID id = owner(tenant, email);
        String token = token(login(email, PASSWORD, null));
        me(token).andExpect(status().isOk()).andExpect(jsonPath("$.permissions[?(@ == 'TENANT_USER_MANAGE')]").exists());

        admin("DELETE FROM identity.user_roles WHERE tenant_id = '" + tenant + "' AND user_id = '" + id + "'");
        me(token).andExpect(status().isOk()).andExpect(jsonPath("$.permissions").isEmpty());

        admin("UPDATE platform.tenants SET status = 'SUSPENDED' WHERE tenant_id = '" + tenant + "'");
        me(token).andExpect(status().isUnauthorized());
        login(email, PASSWORD, null).andExpect(status().isUnauthorized());
        admin("UPDATE platform.tenants SET status = 'ACTIVE' WHERE tenant_id = '" + tenant + "'");
        me(token).andExpect(status().isOk());

        admin("UPDATE identity.tenant_users SET status = 'DEACTIVATED' WHERE tenant_id = '" + tenant + "' AND user_id = '" + id + "'");
        me(token).andExpect(status().isUnauthorized());
        admin("UPDATE identity.tenant_users SET status = 'ACTIVE' WHERE tenant_id = '" + tenant + "' AND user_id = '" + id + "'");
        admin("UPDATE identity.users SET status = 'DEACTIVATED' WHERE user_id = '" + id + "'");
        me(token).andExpect(status().isUnauthorized());
    }

    // ---- refresh and logout ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("refresh: rotates the token, requires the CSRF header, and reuse of an old token ends the whole session")
    void refreshRotationAndReuse() throws Exception {
        UUID tenant = createTenant("ACTIVE");
        String email = "ref-" + uniq() + "@example.test";
        owner(tenant, email);
        ResultActions loginResult = login(email, PASSWORD, null);
        String first = refreshCookie(loginResult);

        refresh(first, false).andExpect(status().isForbidden());
        ResultActions rotated = refresh(first, true).andExpect(status().isOk()).andExpect(jsonPath("$.accessToken").exists());
        String second = refreshCookie(rotated);
        assertThat(second).isNotEqualTo(first);

        refresh(first, true).andExpect(status().isUnauthorized());      // reuse of the rotated token
        refresh(second, true).andExpect(status().isUnauthorized());     // family revoked as a consequence
        assertThat(DB.adminJdbc().queryForObject("SELECT count(*) FROM governance.audit_logs WHERE action = 'REFRESH_TOKEN_REUSE_DETECTED'", Long.class)).isPositive();
        mvc.perform(post("/api/v1/auth/refresh").header("X-Requested-With", "XMLHttpRequest")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("refresh: expired sessions and removed access are refused")
    void refreshExpiryAndRemovedAccess() throws Exception {
        UUID tenant = createTenant("ACTIVE");
        String email = "exp-" + uniq() + "@example.test";
        UUID id = owner(tenant, email);
        String cookie = refreshCookie(login(email, PASSWORD, null));
        admin("UPDATE identity.refresh_tokens SET issued_at = now() - interval '2 days', expires_at = now() - interval '1 minute', "
                + "absolute_expires_at = now() + interval '5 days' WHERE user_id = '" + id + "'");
        refresh(cookie, true).andExpect(status().isUnauthorized());

        String cookie2 = refreshCookie(login(email, PASSWORD, null));
        admin("UPDATE identity.users SET status = 'DEACTIVATED' WHERE user_id = '" + id + "'");
        refresh(cookie2, true).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("logout: revokes the session, clears the cookie, and is harmless without a cookie")
    void logout() throws Exception {
        UUID tenant = createTenant("ACTIVE");
        String email = "out-" + uniq() + "@example.test";
        owner(tenant, email);
        String cookie = refreshCookie(login(email, PASSWORD, null));
        mvc.perform(post("/api/v1/auth/logout").header("X-Requested-With", "XMLHttpRequest")
                        .cookie(new jakarta.servlet.http.Cookie("sp3_refresh", cookie)))
                .andExpect(status().isNoContent());
        refresh(cookie, true).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/logout").header("X-Requested-With", "XMLHttpRequest")).andExpect(status().isNoContent());
        mvc.perform(post("/api/v1/auth/logout")).andExpect(status().isForbidden());
    }

    // ---- bootstrap administrator, password change, and the EPIC-01 API with real tokens ---------------------------------

    @Test
    @DisplayName("bootstrap: the first administrator must change the password, holds no permissions until then, and the setup is idempotent")
    void bootstrapAdminAndPasswordChange() throws Exception {
        long before = jdbc.queryForObject("SELECT count(*) FROM identity.users WHERE user_type = 'PLATFORM'", Long.class);
        bootstrap.run(null);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity.users WHERE user_type = 'PLATFORM'", Long.class)).isEqualTo(before).isEqualTo(1);

        ResultActions first = login(BOOTSTRAP_EMAIL, BOOTSTRAP_INITIAL, null);
        if (first.andReturn().getResponse().getStatus() == 200) {   // not yet changed by another test
            first.andExpect(jsonPath("$.mustChangePassword").value(true));
            String token = token(first);
            mvc.perform(get("/api/v1/tenants").header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
            me(token).andExpect(status().isOk()).andExpect(jsonPath("$.permissions").isEmpty());
            String change = "/api/v1/auth/change-password";
            mvc.perform(post(change).header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("currentPassword", BOOTSTRAP_INITIAL, "newPassword", "short"))))
                    .andExpect(status().isBadRequest());
            mvc.perform(post(change).header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("currentPassword", "Not-the-password-1", "newPassword", BOOTSTRAP_NEW))))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURRENT_PASSWORD"));
            mvc.perform(post(change).header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("currentPassword", BOOTSTRAP_INITIAL, "newPassword", BOOTSTRAP_INITIAL))))
                    .andExpect(status().isBadRequest());
            mvc.perform(post(change).header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("currentPassword", BOOTSTRAP_INITIAL, "newPassword", BOOTSTRAP_NEW))))
                    .andExpect(status().isNoContent());
            login(BOOTSTRAP_EMAIL, BOOTSTRAP_INITIAL, null).andExpect(status().isUnauthorized());
        }
        login(BOOTSTRAP_EMAIL, BOOTSTRAP_NEW, null).andExpect(status().isOk()).andExpect(jsonPath("$.mustChangePassword").value(false))
                .andExpect(jsonPath("$.user.tenantId").doesNotExist())
                .andExpect(jsonPath("$.user.roles[0]").value("PLATFORM_ADMIN"))
                .andExpect(jsonPath("$.user.permissions[?(@ == 'PLATFORM_TENANT_MANAGE')]").exists());
    }

    @Test
    @DisplayName("EPIC-01 with real tokens: a platform administrator manages tenants (actor recorded); a tenant owner cannot")
    void tenantApiWithRealAuthentication() throws Exception {
        String admin = platformAdminToken();
        String slug = "real-" + uniq();
        String created = mvc.perform(post("/api/v1/tenants").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Real " + slug, "slug", slug, "ownerContactEmail", "o@example.test"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode tenant = json.readTree(created);
        assertThat(tenant.get("createdBy").asText()).isEqualTo(platformUserId().toString());
        mvc.perform(get("/api/v1/tenants").header("Authorization", "Bearer " + admin)).andExpect(status().isOk());

        UUID tenantId = createTenant("ACTIVE");
        String email = "own-" + uniq() + "@example.test";
        owner(tenantId, email);
        String ownerToken = token(login(email, PASSWORD, null));
        mvc.perform(get("/api/v1/tenants").header("Authorization", "Bearer " + ownerToken)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/tenants").header("Authorization", "Bearer " + ownerToken).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "X", "slug", "x" + uniq(), "ownerContactEmail", "o@example.test"))))
                .andExpect(status().isForbidden());
    }

    // ---- invitations ------------------------------------------------------------------------------------------------------

    private String invite(UUID tenant, UUID user, String interval) throws Exception {
        String secret = TokenHasher.newSecret();
        admin("INSERT INTO identity.invitations (user_id, tenant_id, token_hash, created_at, expires_at) VALUES ('" + user + "', "
                + (tenant == null ? "NULL" : "'" + tenant + "'") + ", '" + TokenHasher.hash(secret) + "', now() - interval '10 days', now() + interval '" + interval + "')");
        return secret;
    }

    private ResultActions accept(String token, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/invitations/accept").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("token", token, "password", password))));
    }

    @Test
    @DisplayName("invitation: accepting activates the owner, the membership and the PENDING tenant (audited), and cannot be replayed")
    void acceptInvitationActivatesOwnerAndTenant() throws Exception {
        UUID tenant = createTenant("PENDING");
        String email = "invited-" + uniq() + "@example.test";
        UUID user = createUser(email, "TENANT", "INVITED", null);
        member(tenant, user, "INVITED", "TENANT_OWNER");
        String token = invite(tenant, user, "7 days");

        accept(token, "Weak").andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("password"));
        assertThat(jdbc.queryForObject("SELECT status FROM identity.users WHERE user_id = ?", String.class, user)).isEqualTo("INVITED");

        accept(token, PASSWORD).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT status FROM identity.users WHERE user_id = ?", String.class, user)).isEqualTo("ACTIVE");
        // Read as the schema owner: row-level security (correctly) hides memberships from the runtime role without a tenant context.
        assertThat(adminString("SELECT status FROM identity.tenant_users WHERE user_id = '" + user + "'")).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT status FROM platform.tenants WHERE tenant_id = ?", String.class, tenant)).isEqualTo("ACTIVE");
        assertThat(DB.adminJdbc().queryForObject("SELECT count(*) FROM governance.audit_logs WHERE tenant_id = ? AND action = 'TENANT_STATUS_CHANGED' AND actor_user_id = ?",
                Long.class, tenant, user)).isEqualTo(1);
        login(email, PASSWORD, null).andExpect(status().isOk());

        String replay = stripVolatile(accept(token, PASSWORD).andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString());
        String unknown = stripVolatile(accept(TokenHasher.newSecret(), PASSWORD).andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString());
        assertThat(replay).isEqualTo(unknown).contains("INVITATION_INVALID");
    }

    @Test
    @DisplayName("invitation: expired and revoked invitations are rejected with the same generic response, and are audited")
    void invalidInvitations() throws Exception {
        UUID tenant = createTenant("PENDING");
        UUID expiredUser = createUser("exp-" + uniq() + "@example.test", "TENANT", "INVITED", null);
        member(tenant, expiredUser, "INVITED", "TENANT_OWNER");
        String expired = invite(tenant, expiredUser, "-1 minute 1 second");
        // an invitation created 10 days ago that expired one second ago is a valid row (expires_at > created_at)
        accept(expired, PASSWORD).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVITATION_INVALID"));

        UUID revokedUser = createUser("rev-" + uniq() + "@example.test", "TENANT", "INVITED", null);
        member(tenant, revokedUser, "INVITED", "TENANT_ADMIN");
        String revoked = invite(tenant, revokedUser, "7 days");
        admin("UPDATE identity.invitations SET status = 'REVOKED', revoked_at = now() WHERE user_id = '" + revokedUser + "'");
        accept(revoked, PASSWORD).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVITATION_INVALID"));

        assertThat(jdbc.queryForObject("SELECT status FROM platform.tenants WHERE tenant_id = ?", String.class, tenant)).isEqualTo("PENDING");
        assertThat(DB.adminJdbc().queryForObject("SELECT count(*) FROM governance.audit_logs WHERE action = 'INVITATION_REJECTED' AND tenant_id = ?", Long.class, tenant)).isEqualTo(2);
    }

    @Test
    @DisplayName("invitation: a non-owner invitation activates the member but leaves the tenant PENDING")
    void nonOwnerInvitationDoesNotActivateTenant() throws Exception {
        UUID tenant = createTenant("PENDING");
        UUID user = createUser("adm-" + uniq() + "@example.test", "TENANT", "INVITED", null);
        member(tenant, user, "INVITED", "TENANT_ADMIN");
        accept(invite(tenant, user, "7 days"), PASSWORD).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT status FROM platform.tenants WHERE tenant_id = ?", String.class, tenant)).isEqualTo("PENDING");
    }

    // ---- audit hygiene -------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("audit: authentication events exist and never contain passwords, tokens or e-mail addresses")
    void auditContainsNoSecrets() throws Exception {
        UUID tenant = createTenant("ACTIVE");
        String email = "audit-" + uniq() + "@example.test";
        owner(tenant, email);
        login(email, "Wrong-password-123", null).andExpect(status().isUnauthorized());
        String token = token(login(email, PASSWORD, null));
        List<String> details = DB.adminJdbc().queryForList("SELECT details_json::text FROM governance.audit_logs", String.class);
        String everything = String.join("\n", details);
        assertThat(everything).doesNotContain(PASSWORD).doesNotContain("Wrong-password-123").doesNotContain(email)
                .doesNotContain(token).doesNotContain(BOOTSTRAP_INITIAL).doesNotContain(BOOTSTRAP_NEW);
        assertThat(DB.adminJdbc().queryForObject("SELECT count(*) FROM governance.audit_logs WHERE action = 'LOGIN_FAILED'", Long.class)).isPositive();
        assertThat(DB.adminJdbc().queryForObject("SELECT count(*) FROM governance.audit_logs WHERE action = 'LOGIN_SUCCEEDED'", Long.class)).isPositive();
        assertThat(DB.adminJdbc().queryForObject("SELECT count(*) FROM governance.audit_logs WHERE action = 'BOOTSTRAP_ADMIN_CREATED'", Long.class)).isEqualTo(1);
    }
}
