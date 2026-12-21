package com.sp3.foundry.platform.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sp3.foundry.platform.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Verifies the EPIC-05 migrations (V17..V19) against a real PostgreSQL 16 instance: file name, size, checksum and object-key
 * rules, the version, link and job constraints, the immutability and active-tenant triggers, the job claim function, the
 * permission seed, and the least-privilege grants and row-level security of the real (non-owner, non-superuser) runtime role.
 */
class DocumentSchemaMigrationIT {

    private static final UUID USER = UUID.fromString("00000000-0000-0000-0000-00000000aaa1");
    private static final UUID OTHER_USER = UUID.fromString("00000000-0000-0000-0000-00000000aaa2");
    private static final UUID TENANT_A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID TENANT_B = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID TENANT_PENDING = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID TENANT_SUSPENDED = UUID.fromString("00000000-0000-0000-0000-0000000000d1");
    private static final UUID KB_A1 = UUID.fromString("00000000-0000-0000-0000-0000000000e1");
    private static final UUID KB_A2 = UUID.fromString("00000000-0000-0000-0000-0000000000e2");
    private static final UUID KB_B1 = UUID.fromString("00000000-0000-0000-0000-0000000000e3");
    private static final UUID DOC_A = UUID.fromString("00000000-0000-0000-0000-0000000000f1");
    private static final UUID DOC_B = UUID.fromString("00000000-0000-0000-0000-0000000000f3");
    private static final UUID VER_A = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID VER_B = UUID.fromString("00000000-0000-0000-0000-000000000103");
    private static final UUID JOB_B = UUID.fromString("00000000-0000-0000-0000-000000000203");
    private static final String PDF = "application/pdf";
    private static final String CHECKSUM_1 = "a".repeat(64);
    private static final String CHECKSUM_2 = "b".repeat(64);
    private static final String CHECKSUM_3 = "c".repeat(64);
    private static final String ACTOR = "'" + USER + "', '" + USER + "'";

    private static TestDatabase db;

    @BeforeAll
    static void migrateAndSeed() throws SQLException {
        db = TestDatabase.create();
        flyway(db).migrate();
        try (Connection c = admin(db)) {
            exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES "
                    + "('" + USER + "', 'a@example.test', 'A', 'PLATFORM', 'ACTIVE', 'not-a-real-hash'),"
                    + "('" + OTHER_USER + "', 'b@example.test', 'B', 'PLATFORM', 'ACTIVE', 'not-a-real-hash')");
            exec(c, "INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES "
                    + "('" + TENANT_A + "', 'A', 'tenant-a', 'o@example.test', " + ACTOR + "),"
                    + "('" + TENANT_B + "', 'B', 'tenant-b', 'o@example.test', " + ACTOR + "),"
                    + "('" + TENANT_PENDING + "', 'P', 'tenant-p', 'o@example.test', " + ACTOR + "),"
                    + "('" + TENANT_SUSPENDED + "', 'S', 'tenant-s', 'o@example.test', " + ACTOR + ")");
            exec(c, "UPDATE platform.tenants SET status = 'ACTIVE' WHERE tenant_id IN ('" + TENANT_A + "', '" + TENANT_B + "', '" + TENANT_SUSPENDED + "')");
            exec(c, "UPDATE platform.tenants SET status = 'SUSPENDED' WHERE tenant_id = '" + TENANT_SUSPENDED + "'");
            exec(c, kb(KB_A1, TENANT_A, "Fixture A1"));
            exec(c, kb(KB_A2, TENANT_A, "Fixture A2"));
            exec(c, kb(KB_B1, TENANT_B, "Fixture B1"));
            exec(c, doc(DOC_A, TENANT_A, "Manual.pdf"));
            exec(c, version(VER_A, TENANT_A, DOC_A, 1, "Manual.pdf", PDF, 1000, CHECKSUM_1, "key-a1"));
            exec(c, "UPDATE knowledge.documents SET current_version_id = '" + VER_A + "' WHERE document_id = '" + DOC_A + "'");
            exec(c, link(KB_A1, DOC_A, TENANT_A));
            exec(c, doc(DOC_B, TENANT_B, "Manual.pdf"));
            exec(c, version(VER_B, TENANT_B, DOC_B, 1, "Manual.pdf", PDF, 1000, CHECKSUM_2, "key-b1"));
            exec(c, link(KB_B1, DOC_B, TENANT_B));
            // deferred, so that only the claim test ever sees a due job
            exec(c, "INSERT INTO knowledge.ingestion_jobs (job_id, tenant_id, document_id, version_id, requested_by, next_attempt_at) VALUES ('"
                    + JOB_B + "', '" + TENANT_B + "', '" + DOC_B + "', '" + VER_B + "', '" + USER + "', now() + interval '1 hour')");
            exec(c, chunk(TENANT_B, DOC_B, VER_B, 0, "b text", 1));
            exec(c, chunk(TENANT_A, DOC_A, VER_A, 0, "a text", 1));
        }
    }

    private static Flyway flyway(TestDatabase d) {
        return Flyway.configure()
                .dataSource(d.jdbcUrl(), d.adminUser(), d.adminPassword())
                .placeholders(Map.of("app_role", d.appRole()))
                .locations("classpath:db/migration")
                .load();
    }

    private static Connection admin(TestDatabase d) throws SQLException {
        return DriverManager.getConnection(d.jdbcUrl(), d.adminUser(), d.adminPassword());
    }

    private static Connection app() throws SQLException {
        return DriverManager.getConnection(db.jdbcUrl(), db.appRole(), db.appPassword());
    }

    private static void exec(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private static long count(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static String scalar(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    private static String kb(UUID id, UUID tenant, String name) {
        return "INSERT INTO knowledge.knowledge_bases (kb_id, tenant_id, name, created_by, updated_by) VALUES ('" + id + "', '" + tenant + "', '" + name + "', " + ACTOR + ")";
    }

    private static String doc(UUID id, UUID tenant, String fileName) {
        return "INSERT INTO knowledge.documents (document_id, tenant_id, file_name, created_by, updated_by) VALUES ('" + id + "', '" + tenant + "', '" + fileName + "', " + ACTOR + ")";
    }

    private static String version(UUID id, UUID tenant, UUID doc, int number, String name, String mime, long size, String checksum, String key) {
        return "INSERT INTO knowledge.document_versions (version_id, tenant_id, document_id, version_number, original_file_name, mime_type, size_bytes, "
                + "checksum_sha256, object_key, created_by) VALUES ('" + id + "', '" + tenant + "', '" + doc + "', " + number + ", '" + name + "', '" + mime + "', "
                + size + ", '" + checksum + "', 'tenants/" + tenant + "/" + key + "', '" + USER + "')";
    }

    private static String link(UUID kb, UUID doc, UUID tenant) {
        return "INSERT INTO knowledge.kb_documents (kb_id, document_id, tenant_id, name_key, added_by) VALUES ('" + kb + "', '" + doc + "', '" + tenant + "', 'ignored', '" + USER + "')";
    }

    private static String chunk(UUID tenant, UUID doc, UUID ver, int number, String content, Integer page) {
        return "INSERT INTO knowledge.document_chunks (tenant_id, document_id, version_id, chunk_number, content, page_number) VALUES ('" + tenant + "', '" + doc + "', '" + ver + "', "
                + number + ", '" + content + "', " + page + ")";
    }

    private static void setTenant(Connection c, String tenant) throws SQLException {
        try (var ps = c.prepareStatement("SELECT set_config('sp3.tenant_id', ?, true)")) {
            ps.setString(1, tenant);
            ps.execute();
        }
    }

    /** Counts rows as the runtime role inside a transaction with the given tenant context, then rolls back. */
    private static long countAs(String tenant, String sql) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            setTenant(c, tenant);
            long n = count(c, sql);
            c.rollback();
            return n;
        }
    }

    @Test
    @DisplayName("documents: file name rules, archive columns, identity immutability, active-tenant rule")
    void documentRules() throws SQLException {
        try (Connection c = admin(db)) {
            UUID d = UUID.randomUUID();
            assertThatThrownBy(() -> exec(c, doc(d, TENANT_A, " Padded.pdf"))).hasMessageContaining("ck_documents_file_name");
            assertThatThrownBy(() -> exec(c, doc(d, TENANT_A, "a/b.pdf"))).hasMessageContaining("ck_documents_file_name");
            assertThatThrownBy(() -> exec(c, doc(d, TENANT_A, ".."))).hasMessageContaining("ck_documents_file_name");
            assertThatThrownBy(() -> exec(c, doc(d, TENANT_PENDING, "x.pdf"))).hasMessageContaining("only be changed while the tenant is ACTIVE");
            assertThatThrownBy(() -> exec(c, doc(d, TENANT_SUSPENDED, "x.pdf"))).hasMessageContaining("only be changed while the tenant is ACTIVE");
            assertThat(scalar(c, "SELECT status || version || (current_version_id IS NOT NULL) FROM knowledge.documents WHERE document_id = '" + DOC_A + "'"))
                    .isEqualTo("ACTIVE0true");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.documents SET file_name = 'Other.pdf' WHERE document_id = '" + DOC_A + "'")).hasMessageContaining("immutable");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.documents SET created_by = '" + OTHER_USER + "' WHERE document_id = '" + DOC_A + "'")).hasMessageContaining("immutable");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.documents SET status = 'ARCHIVED' WHERE document_id = '" + DOC_A + "'")).hasMessageContaining("ck_documents_archive_columns");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.documents SET current_version_id = '" + UUID.randomUUID() + "' WHERE document_id = '" + DOC_A + "'"))
                    .hasMessageContaining("fk_documents_current_version");
        }
    }

    @Test
    @DisplayName("versions: type, size, checksum, object key, status and error rules; stored file details are immutable")
    void versionRules() throws SQLException {
        try (Connection c = admin(db)) {
            UUID v = UUID.randomUUID();
            assertThatThrownBy(() -> exec(c, version(v, TENANT_A, DOC_A, 1, "Manual.pdf", PDF, 10, CHECKSUM_2, "k"))).hasMessageContaining("uq_document_versions_number");
            assertThatThrownBy(() -> exec(c, version(v, TENANT_A, DOC_A, 2, "Manual.pdf", PDF, 10, CHECKSUM_2, "key-a1"))).hasMessageContaining("uq_document_versions_object_key");
            assertThatThrownBy(() -> exec(c, version(v, TENANT_A, DOC_A, 2, "M.pdf", "image/png", 10, CHECKSUM_2, "k"))).hasMessageContaining("ck_document_versions_mime");
            assertThatThrownBy(() -> exec(c, version(v, TENANT_A, DOC_A, 2, "M.pdf", PDF, 0, CHECKSUM_2, "k"))).hasMessageContaining("ck_document_versions_size");
            assertThatThrownBy(() -> exec(c, version(v, TENANT_A, DOC_A, 2, "M.pdf", PDF, 104857601, CHECKSUM_2, "k"))).hasMessageContaining("ck_document_versions_size");
            assertThatThrownBy(() -> exec(c, version(v, TENANT_A, DOC_A, 2, "M.pdf", PDF, 10, "A".repeat(64), "k"))).hasMessageContaining("ck_document_versions_checksum");
            assertThatThrownBy(() -> exec(c, version(v, TENANT_B, DOC_A, 2, "M.pdf", PDF, 10, CHECKSUM_2, "k"))).hasMessageContaining("Versions can only be added to an ACTIVE document");
            assertThatThrownBy(() -> exec(c, "INSERT INTO knowledge.document_versions (tenant_id, document_id, version_number, original_file_name, mime_type, size_bytes, checksum_sha256, "
                    + "object_key, created_by) VALUES ('" + TENANT_A + "', '" + DOC_A + "', 2, 'M.pdf', '" + PDF + "', 10, '" + CHECKSUM_2 + "', 'tenants/" + TENANT_B + "/k', '" + USER + "')"))
                    .hasMessageContaining("ck_document_versions_object_key");
            String own = "WHERE version_id = '" + VER_A + "'";
            assertThat(scalar(c, "SELECT processing_status || scan_status FROM knowledge.document_versions " + own)).isEqualTo("UPLOADEDNOT_SCANNED");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.document_versions SET processing_status = 'FAILED' " + own)).hasMessageContaining("ck_document_versions_error");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.document_versions SET processing_status = 'READY', error_code = 'X' " + own)).hasMessageContaining("ck_document_versions_error");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.document_versions SET scan_status = 'INFECTED' " + own)).hasMessageContaining("ck_document_versions_infected");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.document_versions SET checksum_sha256 = '" + CHECKSUM_2 + "' " + own)).hasMessageContaining("immutable");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.document_versions SET object_key = 'tenants/" + TENANT_A + "/other' " + own)).hasMessageContaining("immutable");
            exec(c, "UPDATE knowledge.document_versions SET page_count = 3 " + own);
        }
    }

    @Test
    @DisplayName("archive: an archived document accepts no new versions and archived knowledge bases accept no links")
    void archiveRules() throws SQLException {
        try (Connection c = admin(db)) {
            UUID d = UUID.randomUUID();
            exec(c, doc(d, TENANT_A, "ToArchive.pdf"));
            exec(c, "UPDATE knowledge.documents SET status = 'ARCHIVED', archived_by = '" + USER + "', archived_at = now() WHERE document_id = '" + d + "'");
            assertThatThrownBy(() -> exec(c, version(UUID.randomUUID(), TENANT_A, d, 1, "ToArchive.pdf", PDF, 10, CHECKSUM_3, "arch")))
                    .hasMessageContaining("Versions can only be added to an ACTIVE document");
            exec(c, "UPDATE knowledge.knowledge_bases SET status = 'ARCHIVED', archived_by = '" + USER + "', archived_at = now() WHERE kb_id = '" + KB_A2 + "'");
            UUID d2 = UUID.randomUUID();
            exec(c, doc(d2, TENANT_A, "Late.pdf"));
            assertThatThrownBy(() -> exec(c, link(KB_A2, d2, TENANT_A))).hasMessageContaining("ACTIVE knowledge base");
        }
    }

    @Test
    @DisplayName("links: file name unique per knowledge base ignoring case, tenant must match, name key comes from the document")
    void linkRules() throws SQLException {
        try (Connection c = admin(db)) {
            assertThat(scalar(c, "SELECT name_key FROM knowledge.kb_documents WHERE document_id = '" + DOC_A + "'")).isEqualTo("manual.pdf");
            UUID d = UUID.randomUUID();
            exec(c, doc(d, TENANT_A, "MANUAL.PDF"));
            assertThatThrownBy(() -> exec(c, link(KB_A1, d, TENANT_A))).hasMessageContaining("uq_kb_documents_name");
            assertThatThrownBy(() -> exec(c, link(KB_B1, DOC_A, TENANT_A))).satisfiesAnyOf(
                    e -> assertThat(e).hasMessageContaining("fk_kb_documents_kb"), e -> assertThat(e).hasMessageContaining("ACTIVE knowledge base"));
            assertThatThrownBy(() -> exec(c, link(KB_A1, DOC_B, TENANT_B))).satisfiesAnyOf(
                    e -> assertThat(e).hasMessageContaining("fk_kb_documents_kb"), e -> assertThat(e).hasMessageContaining("ACTIVE knowledge base"));
        }
    }

    @Test
    @DisplayName("jobs: one open job per version, lease and finish rules, attempt limit")
    void jobRules() throws SQLException {
        try (Connection c = admin(db)) {
            String other = "INSERT INTO knowledge.ingestion_jobs (tenant_id, document_id, version_id, requested_by) VALUES ('" + TENANT_B + "', '" + DOC_B + "', '" + VER_B + "', '" + USER + "')";
            assertThatThrownBy(() -> exec(c, other)).hasMessageContaining("uq_ingestion_jobs_open_per_version");
            String job = "WHERE job_id = '" + JOB_B + "'";
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.ingestion_jobs SET status = 'RUNNING' " + job)).hasMessageContaining("ck_ingestion_jobs_lease");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.ingestion_jobs SET status = 'SUCCEEDED' " + job)).hasMessageContaining("ck_ingestion_jobs_finished");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.ingestion_jobs SET attempt_count = 4 " + job)).hasMessageContaining("ck_ingestion_jobs_attempts");
            assertThatThrownBy(() -> exec(c, "INSERT INTO knowledge.ingestion_jobs (tenant_id, document_id, version_id, requested_by) VALUES ('" + TENANT_A + "', '" + DOC_B + "', '" + VER_B + "', '" + USER + "')"))
                    .satisfiesAnyOf(e -> assertThat(e).hasMessageContaining("fk_ingestion_jobs_version"),
                            e -> assertThat(e).hasMessageContaining("uq_ingestion_jobs_open_per_version"));
        }
    }

    @Test
    @DisplayName("claim: leases due jobs only, re-leases after expiry, closes jobs that ran out of attempts")
    void claimJob() throws SQLException {
        UUID doc = UUID.randomUUID();
        UUID ver = UUID.randomUUID();
        UUID job = UUID.randomUUID();
        try (Connection c = admin(db)) {
            exec(c, doc(doc, TENANT_A, "Claim.pdf"));
            exec(c, version(ver, TENANT_A, doc, 1, "Claim.pdf", PDF, 10, CHECKSUM_3, "claim"));
            exec(c, "INSERT INTO knowledge.ingestion_jobs (job_id, tenant_id, document_id, version_id, requested_by, next_attempt_at) VALUES ('" + job + "', '" + TENANT_A
                    + "', '" + doc + "', '" + ver + "', '" + USER + "', now() + interval '1 hour')");
            // the application sets QUEUED when it creates the job; the claim function moves QUEUED to PROCESSING
            exec(c, "UPDATE knowledge.document_versions SET processing_status = 'QUEUED' WHERE version_id = '" + ver + "'");
        }
        try (Connection app = app()) {
            assertThat(claim(app, "w1")).isNull();
            try (Connection c = admin(db)) {
                exec(c, "UPDATE knowledge.ingestion_jobs SET next_attempt_at = now() WHERE job_id = '" + job + "'");
            }
            assertThat(claim(app, "w1")).isEqualTo(job + "/1");
            assertThat(claim(app, "w2")).isNull();
            try (Connection c = admin(db)) {
                assertThat(scalar(c, "SELECT status || locked_by || attempt_count FROM knowledge.ingestion_jobs WHERE job_id = '" + job + "'")).isEqualTo("RUNNINGw11");
                assertThat(scalar(c, "SELECT processing_status FROM knowledge.document_versions WHERE version_id = '" + ver + "'")).isEqualTo("PROCESSING");
                exec(c, "UPDATE knowledge.ingestion_jobs SET lease_until = now() - interval '1 second' WHERE job_id = '" + job + "'");
            }
            assertThat(claim(app, "w2")).isEqualTo(job + "/2");
            try (Connection c = admin(db)) {
                assertThat(scalar(c, "SELECT outcome || error_code FROM knowledge.ingestion_attempts WHERE job_id = '" + job + "' AND attempt_number = 1")).isEqualTo("FAILEDLEASE_EXPIRED");
                exec(c, "UPDATE knowledge.ingestion_jobs SET attempt_count = 3, lease_until = now() - interval '1 second' WHERE job_id = '" + job + "'");
            }
            assertThat(claim(app, "w3")).isNull();
            try (Connection c = admin(db)) {
                assertThat(scalar(c, "SELECT status || error_code FROM knowledge.ingestion_jobs WHERE job_id = '" + job + "'")).isEqualTo("FAILEDMAX_ATTEMPTS_EXCEEDED");
                assertThat(scalar(c, "SELECT processing_status || error_code FROM knowledge.document_versions WHERE version_id = '" + ver + "'")).isEqualTo("FAILEDMAX_ATTEMPTS_EXCEEDED");
            }
            assertThatThrownBy(() -> claim(app, "")).hasMessageContaining("worker name");
            assertThatThrownBy(() -> claimWithLease(app, "w", 1)).hasMessageContaining("lease must be");
        }
    }

    private static String claim(Connection c, String worker) throws SQLException {
        return claimWithLease(c, worker, 60);
    }

    private static String claimWithLease(Connection c, String worker, int seconds) throws SQLException {
        try (var ps = c.prepareStatement("SELECT out_job_id, out_attempt_number FROM knowledge.claim_ingestion_job(?, ?)")) {
            ps.setString(1, worker);
            ps.setInt(2, seconds);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) + "/" + rs.getInt(2) : null;
            }
        }
    }

    @Test
    @DisplayName("chunks: numbering, content and page rules; chunks follow their version's tenant")
    void chunkRules() throws SQLException {
        try (Connection c = admin(db)) {
            assertThatThrownBy(() -> exec(c, chunk(TENANT_A, DOC_A, VER_A, 0, "again", 1))).hasMessageContaining("uq_document_chunks_number");
            assertThatThrownBy(() -> exec(c, chunk(TENANT_A, DOC_A, VER_A, 1, "", 1))).hasMessageContaining("ck_document_chunks_content");
            assertThatThrownBy(() -> exec(c, chunk(TENANT_A, DOC_A, VER_A, 1, "x", 0))).hasMessageContaining("ck_document_chunks_page");
            assertThatThrownBy(() -> exec(c, chunk(TENANT_B, DOC_A, VER_A, 1, "x", 1))).hasMessageContaining("fk_document_chunks_version");
        }
    }

    @Test
    @DisplayName("permissions: read for all four tenant roles, manage for owner and admin only, nothing for platform administrators")
    void permissionSeed() throws SQLException {
        try (Connection c = admin(db)) {
            String roles = "SELECT string_agg(r.code, ',' ORDER BY r.code) FROM identity.role_permissions rp JOIN identity.roles r USING (role_id) "
                    + "JOIN identity.permissions p USING (permission_id) WHERE p.code = '%s'";
            assertThat(scalar(c, roles.formatted("TENANT_DOC_READ"))).isEqualTo("TENANT_ADMIN,TENANT_MEMBER,TENANT_OWNER,TENANT_REVIEWER");
            assertThat(scalar(c, roles.formatted("TENANT_DOC_MANAGE"))).isEqualTo("TENANT_ADMIN,TENANT_OWNER");
        }
    }

    @Test
    @DisplayName("grants and row-level security: tenant-only visibility, no delete except on chunks, cross-tenant writes refused")
    void grantsAndRowLevelSecurity() throws SQLException {
        for (String table : new String[] {"documents", "document_versions", "kb_documents", "document_chunks"}) {
            String all = "SELECT count(*) FROM knowledge." + table;
            assertThat(countAs("", all)).as(table + " without tenant").isZero();
            assertThat(countAs(UUID.randomUUID().toString(), all)).as(table + " unknown tenant").isZero();
            assertThat(countAs(TENANT_A.toString(), all)).as(table + " tenant A").isPositive();
            assertThat(countAs(TENANT_A.toString(), all + " WHERE tenant_id <> '" + TENANT_A + "'")).as(table + " A sees only A").isZero();
            assertThat(countAs(TENANT_B.toString(), all + " WHERE tenant_id <> '" + TENANT_B + "'")).as(table + " B sees only B").isZero();
        }
        assertThat(countAs(TENANT_A.toString(), "SELECT count(*) FROM knowledge.ingestion_jobs WHERE tenant_id = '" + TENANT_B + "'")).isZero();
        assertThat(countAs("", "SELECT count(*) FROM knowledge.ingestion_jobs")).isZero();
        assertThat(countAs(TENANT_B.toString(), "SELECT count(*) FROM knowledge.ingestion_jobs")).isEqualTo(1);

        try (Connection c = app()) {
            c.setAutoCommit(false);
            setTenant(c, TENANT_A.toString());
            exec(c, doc(UUID.randomUUID(), TENANT_A, "Runtime.pdf"));
            assertThatThrownBy(() -> exec(c, doc(UUID.randomUUID(), TENANT_B, "Cross.pdf"))).hasMessageContaining("row-level security");
            c.rollback();
        }
        try (Connection c = app()) {
            c.setAutoCommit(false);
            setTenant(c, TENANT_A.toString());
            try (Statement s = c.createStatement()) {
                assertThat(s.executeUpdate("UPDATE knowledge.documents SET version = version + 1 WHERE tenant_id = '" + TENANT_B + "'")).isZero();
                assertThat(s.executeUpdate("DELETE FROM knowledge.document_chunks WHERE tenant_id = '" + TENANT_B + "'")).isZero();
            }
            c.rollback();
        }
        try (Connection c = app()) {
            for (String table : new String[] {"documents", "document_versions", "kb_documents", "ingestion_jobs", "ingestion_attempts"}) {
                assertThatThrownBy(() -> exec(c, "DELETE FROM knowledge." + table)).hasMessageContaining("permission denied");
            }
            assertThatThrownBy(() -> exec(c, "TRUNCATE knowledge.document_chunks")).hasMessageContaining("permission denied");
        }
        try (Connection c = admin(db)) {
            assertThat(count(c, "SELECT count(*) FROM pg_roles WHERE rolname = '" + db.appRole() + "' AND NOT rolsuper AND NOT rolbypassrls")).isEqualTo(1);
        }
    }
}
