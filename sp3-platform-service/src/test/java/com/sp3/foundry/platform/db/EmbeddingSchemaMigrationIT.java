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
 * Verifies the EPIC-06 migrations (V20, V21) against a real PostgreSQL with the pgvector extension: the INDEXED status rules,
 * the embedding model of a knowledge base, the vector table (size, keys, cascade), the indexing claim function, and the
 * grants and row-level security of the real runtime role. The database user in SP3_TEST_PG_USER must be allowed to create
 * the extension (a superuser is).
 */
class EmbeddingSchemaMigrationIT {

    private static final UUID USER = UUID.fromString("00000000-0000-0000-0000-00000000aaa1");
    private static final UUID TENANT_A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID TENANT_B = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID PROVIDER = UUID.fromString("00000000-0000-0000-0000-000000000301");
    private static final UUID MODEL_1024 = UUID.fromString("00000000-0000-0000-0000-000000000311");
    private static final UUID MODEL_768 = UUID.fromString("00000000-0000-0000-0000-000000000312");
    private static final UUID MODEL_CHAT = UUID.fromString("00000000-0000-0000-0000-000000000313");
    private static final UUID MODEL_1024_B = UUID.fromString("00000000-0000-0000-0000-000000000314");
    private static final UUID CFG_A = UUID.fromString("00000000-0000-0000-0000-000000000321");
    private static final UUID CFG_A_768 = UUID.fromString("00000000-0000-0000-0000-000000000322");
    private static final UUID CFG_B = UUID.fromString("00000000-0000-0000-0000-000000000323");
    private static final UUID CFG_A_CHAT = UUID.fromString("00000000-0000-0000-0000-000000000324");
    private static final UUID CFG_A_2 = UUID.fromString("00000000-0000-0000-0000-000000000326");
    private static final String ACTOR = "'" + USER + "', '" + USER + "'";
    private static final String VEC_1024 = "(SELECT array_agg(0.01::real) FROM generate_series(1, 1024))::vector";
    private static final String VEC_768 = "(SELECT array_agg(0.01::real) FROM generate_series(1, 768))::vector";

    private static TestDatabase db;
    private static int sequence = 0;

    /** Ids of one self-contained knowledge base with one document, one version and two chunks (version stays UPLOADED). */
    private record Fixture(UUID tenant, UUID kb, UUID doc, UUID ver, UUID chunk0, UUID chunk1) {}

    @BeforeAll
    static void migrateAndSeed() throws SQLException {
        db = TestDatabase.create();
        Flyway.configure().dataSource(db.jdbcUrl(), db.adminUser(), db.adminPassword())
                .placeholders(Map.of("app_role", db.appRole())).locations("classpath:db/migration").load().migrate();
        try (Connection c = admin()) {
            exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES "
                    + "('" + USER + "', 'a@example.test', 'A', 'PLATFORM', 'ACTIVE', 'not-a-real-hash')");
            exec(c, "INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES "
                    + "('" + TENANT_A + "', 'A', 'tenant-a', 'o@example.test', " + ACTOR + "),"
                    + "('" + TENANT_B + "', 'B', 'tenant-b', 'o@example.test', " + ACTOR + ")");
            exec(c, "UPDATE platform.tenants SET status = 'ACTIVE'");
            exec(c, "INSERT INTO ai_model.model_providers (provider_id, code, name, status, approved_by, approved_at, created_by, updated_by) "
                    + "VALUES ('" + PROVIDER + "', 'NVIDIA', 'Nvidia', 'ACTIVE', '" + USER + "', now(), " + ACTOR + ")");
            exec(c, embeddingModel(MODEL_1024, "embed-1024", 1024));
            exec(c, embeddingModel(MODEL_768, "embed-768", 768));
            exec(c, embeddingModel(MODEL_1024_B, "embed-1024b", 1024));
            exec(c, "INSERT INTO ai_model.model_catalog (model_id, provider_id, model_code, display_name, supports_chat, created_by, updated_by) "
                    + "VALUES ('" + MODEL_CHAT + "', '" + PROVIDER + "', 'chat-1', 'Chat', true, " + ACTOR + ")");
            exec(c, config(CFG_A, TENANT_A, MODEL_1024, "EMBEDDING"));
            exec(c, config(CFG_A_768, TENANT_A, MODEL_768, "EMBEDDING"));
            exec(c, config(CFG_B, TENANT_B, MODEL_1024, "EMBEDDING"));
            exec(c, config(CFG_A_CHAT, TENANT_A, MODEL_CHAT, "CHAT"));
            exec(c, config(CFG_A_2, TENANT_A, MODEL_1024_B, "EMBEDDING"));
        }
    }

    private static Connection admin() throws SQLException {
        return DriverManager.getConnection(db.jdbcUrl(), db.adminUser(), db.adminPassword());
    }

    private static Connection app() throws SQLException {
        return DriverManager.getConnection(db.jdbcUrl(), db.appRole(), db.appPassword());
    }

    private static void exec(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private static String scalar(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    private static String embeddingModel(UUID id, String code, int dims) {
        return "INSERT INTO ai_model.model_catalog (model_id, provider_id, model_code, display_name, supports_embedding, embedding_dimensions, created_by, updated_by) "
                + "VALUES ('" + id + "', '" + PROVIDER + "', '" + code + "', '" + code + "', true, " + dims + ", " + ACTOR + ")";
    }

    private static String config(UUID id, UUID tenant, UUID model, String purpose) {
        return "INSERT INTO ai_model.tenant_model_configs (config_id, tenant_id, model_id, purpose, created_by, updated_by) VALUES ('"
                + id + "', '" + tenant + "', '" + model + "', '" + purpose + "', " + ACTOR + ")";
    }

    private static synchronized Fixture fixture(UUID tenant, UUID kbConfig) throws SQLException {
        int n = ++sequence;
        UUID kb = UUID.randomUUID();
        UUID doc = UUID.randomUUID();
        UUID ver = UUID.randomUUID();
        String checksum = String.format("%064x", n);
        try (Connection c = admin()) {
            exec(c, "INSERT INTO knowledge.knowledge_bases (kb_id, tenant_id, name, created_by, updated_by) VALUES ('" + kb + "', '" + tenant + "', 'KB " + n + "', " + ACTOR + ")");
            exec(c, "INSERT INTO knowledge.documents (document_id, tenant_id, file_name, created_by, updated_by) VALUES ('" + doc + "', '" + tenant + "', 'f" + n + ".pdf', " + ACTOR + ")");
            exec(c, "INSERT INTO knowledge.document_versions (version_id, tenant_id, document_id, version_number, original_file_name, mime_type, size_bytes, "
                    + "checksum_sha256, object_key, created_by) VALUES ('" + ver + "', '" + tenant + "', '" + doc + "', 1, 'f.pdf', 'application/pdf', 10, '" + checksum
                    + "', 'tenants/" + tenant + "/k" + n + "', '" + USER + "')");
            exec(c, "UPDATE knowledge.documents SET current_version_id = '" + ver + "' WHERE document_id = '" + doc + "'");
            exec(c, "INSERT INTO knowledge.kb_documents (kb_id, document_id, tenant_id, name_key, added_by) VALUES ('" + kb + "', '" + doc + "', '" + tenant + "', 'x', '" + USER + "')");
            exec(c, "INSERT INTO knowledge.document_chunks (tenant_id, document_id, version_id, chunk_number, content, page_number) VALUES "
                    + "('" + tenant + "', '" + doc + "', '" + ver + "', 0, 'first', 1), ('" + tenant + "', '" + doc + "', '" + ver + "', 1, 'second', 1)");
            if (kbConfig != null) {
                exec(c, "UPDATE knowledge.knowledge_bases SET embedding_config_id = '" + kbConfig + "' WHERE kb_id = '" + kb + "'");
            }
            UUID c0 = UUID.fromString(scalar(c, "SELECT chunk_id FROM knowledge.document_chunks WHERE version_id = '" + ver + "' AND chunk_number = 0"));
            UUID c1 = UUID.fromString(scalar(c, "SELECT chunk_id FROM knowledge.document_chunks WHERE version_id = '" + ver + "' AND chunk_number = 1"));
            return new Fixture(tenant, kb, doc, ver, c0, c1);
        }
    }

    private static String embedding(Fixture f, UUID chunk, String vector) {
        return "INSERT INTO knowledge.chunk_embeddings (chunk_id, tenant_id, document_id, version_id, embedding_model_code, embedding, token_count) VALUES ('"
                + chunk + "', '" + f.tenant() + "', '" + f.doc() + "', '" + f.ver() + "', 'embed-1024', " + vector + ", 5)";
    }

    @Test
    @DisplayName("extension: pgvector is installed and the vector column has 1024 dimensions")
    void extensionAndSize() throws SQLException {
        Fixture f = fixture(TENANT_A, null);
        try (Connection c = admin()) {
            assertThat(scalar(c, "SELECT count(*) FROM pg_extension WHERE extname = 'vector'")).isEqualTo("1");
            exec(c, embedding(f, f.chunk0(), VEC_1024));
            assertThat(scalar(c, "SELECT vector_dims(embedding) FROM knowledge.chunk_embeddings WHERE chunk_id = '" + f.chunk0() + "'")).isEqualTo("1024");
            assertThatThrownBy(() -> exec(c, embedding(f, f.chunk1(), VEC_768))).hasMessageContaining("1024");
        }
    }

    @Test
    @DisplayName("versions: INDEXED needs indexed_at and vice versa; lease and attempt rules")
    void versionRules() throws SQLException {
        Fixture f = fixture(TENANT_A, null);
        String own = "WHERE version_id = '" + f.ver() + "'";
        try (Connection c = admin()) {
            exec(c, "UPDATE knowledge.document_versions SET processing_status = 'READY' " + own);
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.document_versions SET processing_status = 'INDEXED' " + own)).hasMessageContaining("ck_document_versions_indexed_at");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.document_versions SET indexed_at = now() " + own)).hasMessageContaining("ck_document_versions_indexed_at");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.document_versions SET index_locked_by = 'w' " + own)).hasMessageContaining("ck_document_versions_index_lease");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.document_versions SET index_attempts = -1 " + own)).hasMessageContaining("ck_document_versions_index_attempts");
            exec(c, "UPDATE knowledge.document_versions SET processing_status = 'INDEXED', indexed_at = now() " + own);
            assertThat(scalar(c, "SELECT processing_status FROM knowledge.document_versions " + own)).isEqualTo("INDEXED");
        }
    }

    @Test
    @DisplayName("knowledge base model: own tenant, EMBEDDING purpose, 1024 dimensions; locked while vectors exist")
    void knowledgeBaseModel() throws SQLException {
        Fixture f = fixture(TENANT_A, null);
        String kb = "WHERE kb_id = '" + f.kb() + "'";
        try (Connection c = admin()) {
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET embedding_config_id = '" + CFG_B + "' " + kb)).hasMessageContaining("this tenant");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET embedding_config_id = '" + CFG_A_CHAT + "' " + kb)).hasMessageContaining("not enabled for embeddings");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET embedding_config_id = '" + CFG_A_768 + "' " + kb)).hasMessageContaining("1024 dimensions");
            exec(c, "UPDATE knowledge.knowledge_bases SET embedding_config_id = '" + CFG_A + "' " + kb);
            exec(c, "UPDATE knowledge.knowledge_bases SET name = 'Renamed " + f.kb() + "' " + kb);
            exec(c, embedding(f, f.chunk0(), VEC_1024));
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET embedding_config_id = '" + CFG_A_2 + "' " + kb)).hasMessageContaining("cannot change while vectors exist");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET embedding_config_id = NULL " + kb)).hasMessageContaining("cannot be removed while vectors exist");
            exec(c, "DELETE FROM knowledge.chunk_embeddings WHERE version_id = '" + f.ver() + "'");
            exec(c, "UPDATE knowledge.knowledge_bases SET embedding_config_id = '" + CFG_A_2 + "' " + kb);
            assertThat(scalar(c, "SELECT embedding_config_id::text FROM knowledge.knowledge_bases " + kb)).isEqualTo(CFG_A_2.toString());
        }
    }

    @Test
    @DisplayName("embeddings: one per chunk, keys must match the chunk, deleted with the chunk")
    void embeddingKeys() throws SQLException {
        Fixture a = fixture(TENANT_A, null);
        Fixture b = fixture(TENANT_B, null);
        try (Connection c = admin()) {
            exec(c, embedding(a, a.chunk0(), VEC_1024));
            assertThatThrownBy(() -> exec(c, embedding(a, a.chunk0(), VEC_1024))).hasMessageContaining("chunk_embeddings_pkey");
            Fixture wrongTenant = new Fixture(TENANT_B, a.kb(), a.doc(), a.ver(), a.chunk1(), a.chunk1());
            assertThatThrownBy(() -> exec(c, embedding(wrongTenant, a.chunk1(), VEC_1024))).hasMessageContaining("fk_chunk_embeddings_chunk");
            Fixture wrongDoc = new Fixture(TENANT_A, a.kb(), b.doc(), a.ver(), a.chunk1(), a.chunk1());
            assertThatThrownBy(() -> exec(c, embedding(wrongDoc, a.chunk1(), VEC_1024))).hasMessageContaining("fk_chunk_embeddings_chunk");
            assertThatThrownBy(() -> exec(c, embedding(a, b.chunk0(), VEC_1024))).hasMessageContaining("fk_chunk_embeddings_chunk");
            assertThatThrownBy(() -> exec(c, "INSERT INTO knowledge.chunk_embeddings (chunk_id, tenant_id, document_id, version_id, embedding_model_code, embedding) VALUES ('"
                    + a.chunk1() + "', '" + a.tenant() + "', '" + a.doc() + "', '" + a.ver() + "', ' ', " + VEC_1024 + ")")).hasMessageContaining("ck_chunk_embeddings_model");
        }
        try (Connection c = app()) {
            c.setAutoCommit(false);
            setTenant(c, TENANT_A);
            exec(c, "DELETE FROM knowledge.document_chunks WHERE chunk_id = '" + a.chunk0() + "'");
            assertThat(scalar(c, "SELECT count(*) FROM knowledge.chunk_embeddings WHERE chunk_id = '" + a.chunk0() + "'")).isEqualTo("0");
            c.rollback();
        }
    }

    @Test
    @DisplayName("claim_indexing_version: due versions only, leases, backoff, attempt limit, skips")
    void claim() throws SQLException {
        Fixture f = fixture(TENANT_A, CFG_A);
        Fixture noModel = fixture(TENANT_A, null);
        String own = "WHERE version_id = '" + f.ver() + "'";
        try (Connection c = admin(); Connection a = app()) {
            exec(c, "UPDATE knowledge.document_versions SET processing_status = 'READY' WHERE version_id IN ('" + f.ver() + "', '" + noModel.ver() + "')");
            assertThat(scalar(a, "SELECT out_version_id::text || '/' || out_attempt_number FROM knowledge.claim_indexing_version('w1', 60, 3)"))
                    .isEqualTo(f.ver() + "/1");
            assertThat(scalar(c, "SELECT index_attempts || index_locked_by FROM knowledge.document_versions " + own)).isEqualTo("1w1");
            assertThat(scalar(a, "SELECT count(*) FROM knowledge.claim_indexing_version('w2', 60, 3)")).isEqualTo("0");

            exec(c, "UPDATE knowledge.document_versions SET index_lease_until = now() - interval '1 second' " + own);
            assertThat(scalar(a, "SELECT out_attempt_number FROM knowledge.claim_indexing_version('w2', 60, 3)")).isEqualTo("2");

            exec(c, "UPDATE knowledge.document_versions SET index_locked_by = NULL, index_lease_until = NULL, index_next_attempt_at = now() + interval '1 hour' " + own);
            assertThat(scalar(a, "SELECT count(*) FROM knowledge.claim_indexing_version('w2', 60, 3)")).isEqualTo("0");

            exec(c, "UPDATE knowledge.document_versions SET index_next_attempt_at = NULL, index_attempts = 3 " + own);
            assertThat(scalar(a, "SELECT count(*) FROM knowledge.claim_indexing_version('w2', 60, 3)")).isEqualTo("0");
            assertThat(scalar(c, "SELECT processing_status || error_code FROM knowledge.document_versions " + own)).isEqualTo("FAILEDMAX_ATTEMPTS_EXCEEDED");

            exec(c, "UPDATE knowledge.document_versions SET processing_status = 'READY', error_code = NULL, index_attempts = 0 " + own);
            exec(c, "UPDATE ai_model.tenant_model_configs SET enabled = false WHERE config_id = '" + CFG_A + "'");
            assertThat(scalar(a, "SELECT count(*) FROM knowledge.claim_indexing_version('w1', 60, 3)")).isEqualTo("0");
            exec(c, "UPDATE ai_model.tenant_model_configs SET enabled = true WHERE config_id = '" + CFG_A + "'");

            exec(c, "UPDATE knowledge.documents SET status = 'ARCHIVED', archived_by = '" + USER + "', archived_at = now() WHERE document_id = '" + f.doc() + "'");
            assertThat(scalar(a, "SELECT count(*) FROM knowledge.claim_indexing_version('w1', 60, 3)")).isEqualTo("0");
            exec(c, "UPDATE knowledge.documents SET status = 'ACTIVE', archived_by = NULL, archived_at = NULL WHERE document_id = '" + f.doc() + "'");

            exec(c, "UPDATE knowledge.document_versions SET processing_status = 'INDEXED', indexed_at = now() " + own);
            assertThat(scalar(a, "SELECT count(*) FROM knowledge.claim_indexing_version('w1', 60, 3)")).isEqualTo("0");

            assertThatThrownBy(() -> exec(a, "SELECT * FROM knowledge.claim_indexing_version('', 60, 3)")).hasMessageContaining("worker name");
            assertThatThrownBy(() -> exec(a, "SELECT * FROM knowledge.claim_indexing_version('w', 1, 3)")).hasMessageContaining("lease must be");
            assertThatThrownBy(() -> exec(a, "SELECT * FROM knowledge.claim_indexing_version('w', 60, 0)")).hasMessageContaining("attempt limit");
        }
    }

    @Test
    @DisplayName("runtime role: tenant-only rows, insert and delete but no update, exact cosine search works")
    void runtimeRole() throws SQLException {
        Fixture a = fixture(TENANT_A, null);
        Fixture b = fixture(TENANT_B, null);
        try (Connection c = admin()) {
            exec(c, embedding(a, a.chunk0(), VEC_1024));
            exec(c, embedding(b, b.chunk0(), VEC_1024));
        }
        try (Connection c = app()) {
            c.setAutoCommit(false);
            assertThat(scalar(c, "SELECT count(*) FROM knowledge.chunk_embeddings")).isEqualTo("0");
            setTenant(c, TENANT_A);
            assertThat(scalar(c, "SELECT count(*) FROM knowledge.chunk_embeddings WHERE version_id = '" + a.ver() + "'")).isEqualTo("1");
            assertThat(scalar(c, "SELECT count(*) FROM knowledge.chunk_embeddings WHERE version_id = '" + b.ver() + "'")).isEqualTo("0");
            assertThatThrownBy(() -> exec(c, embedding(b, b.chunk1(), VEC_1024))).hasMessageContaining("row-level security");
            c.rollback();

            setTenant(c, TENANT_A);
            exec(c, embedding(a, a.chunk1(), VEC_1024));
            assertThat(scalar(c, "SELECT count(*) FROM (SELECT 1 FROM knowledge.chunk_embeddings e WHERE e.version_id = '" + a.ver()
                    + "' ORDER BY e.embedding <=> " + VEC_1024 + " LIMIT 5) s")).isEqualTo("2");
            c.rollback();

            setTenant(c, TENANT_A);
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.chunk_embeddings SET token_count = 1")).hasMessageContaining("permission denied");
            c.rollback();

            setTenant(c, TENANT_B);
            exec(c, "DELETE FROM knowledge.chunk_embeddings WHERE chunk_id = '" + a.chunk0() + "'");
            c.rollback();
            setTenant(c, TENANT_A);
            assertThat(scalar(c, "SELECT count(*) FROM knowledge.chunk_embeddings WHERE chunk_id = '" + a.chunk0() + "'")).isEqualTo("1");
            exec(c, "DELETE FROM knowledge.chunk_embeddings WHERE chunk_id = '" + a.chunk0() + "'");
            assertThat(scalar(c, "SELECT count(*) FROM knowledge.chunk_embeddings WHERE chunk_id = '" + a.chunk0() + "'")).isEqualTo("0");
            c.rollback();
        }
    }

    private static void setTenant(Connection c, UUID tenant) throws SQLException {
        try (var ps = c.prepareStatement("SELECT set_config('sp3.tenant_id', ?, true)")) {
            ps.setString(1, tenant.toString());
            ps.execute();
        }
    }
}
