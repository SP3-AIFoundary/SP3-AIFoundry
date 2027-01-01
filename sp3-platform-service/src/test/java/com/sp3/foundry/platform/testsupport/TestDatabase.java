package com.sp3.foundry.platform.testsupport;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * A throwaway PostgreSQL database plus a least-privilege runtime role, created fresh for each caller.
 *
 * <p>Two sources, chosen automatically:
 * <ol>
 *   <li>External server, when {@code SP3_TEST_PG_URL}, {@code SP3_TEST_PG_USER} and {@code SP3_TEST_PG_PASSWORD}
 *       are set (for machines without Docker). The user needs the rights to create databases and roles.
 *       Only newly created {@code sp3_it_*} databases and roles are touched, and they are dropped when the JVM exits.</li>
 *   <li>Otherwise a PostgreSQL 16 Testcontainers container (requires Docker).</li>
 * </ol>
 * The runtime role's password is random per run and never leaves the test JVM.
 */
public record TestDatabase(String jdbcUrl, String adminUser, String adminPassword, String appRole, String appPassword) {

    private static PostgreSQLContainer<?> container;

    /**
     * A JdbcTemplate that runs as the database owner. Since EPIC-11 the audit log has row-level security, so a test that reads
     * audit rows with the runtime role and no tenant context sees nothing; tests read the log through this one instead.
     */
    public JdbcTemplate adminJdbc() {
        return new JdbcTemplate(new DriverManagerDataSource(jdbcUrl, adminUser, adminPassword));
    }

    public static synchronized TestDatabase create() {
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String dbName = "sp3_it_" + id;
        String role = "sp3_it_app_" + id;
        String appPassword = UUID.randomUUID().toString();

        String externalUrl = System.getenv("SP3_TEST_PG_URL");
        try {
            if (externalUrl != null && !externalUrl.isBlank()) {
                String user = required("SP3_TEST_PG_USER");
                String password = required("SP3_TEST_PG_PASSWORD");
                provision(externalUrl, user, password, dbName, role, appPassword);
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    try {
                        exec(externalUrl, user, password, "DROP DATABASE IF EXISTS " + dbName + " WITH (FORCE)");
                        exec(externalUrl, user, password, "DROP ROLE IF EXISTS " + role);
                    } catch (SQLException ignored) {
                        // best-effort cleanup of test-only objects
                    }
                }));
                return new TestDatabase(withDatabase(externalUrl, dbName), user, password, role, appPassword);
            }

            if (container == null) {
                if (!DockerClientFactory.instance().isDockerAvailable()) {
                    throw new IllegalStateException(
                            "Docker is not available. Start Docker, or run the tests against a local PostgreSQL 16 server by "
                                    + "setting SP3_TEST_PG_URL (e.g. jdbc:postgresql://localhost:5432/postgres), "
                                    + "SP3_TEST_PG_USER and SP3_TEST_PG_PASSWORD. See sp3-documentation/EPIC-01-setup.md.");
                }
                container = new PostgreSQLContainer<>("postgres:16-alpine");
                container.start();
            }
            provision(container.getJdbcUrl(), container.getUsername(), container.getPassword(), dbName, role, appPassword);
            return new TestDatabase(
                    withDatabase(container.getJdbcUrl(), dbName),
                    container.getUsername(), container.getPassword(), role, appPassword);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not prepare the test database: " + e.getMessage(), e);
        }
    }

    private static void provision(String url, String user, String password, String dbName, String role, String appPassword)
            throws SQLException {
        exec(url, user, password, "CREATE DATABASE " + dbName);
        exec(url, user, password, "CREATE ROLE " + role + " LOGIN PASSWORD '" + appPassword + "' NOSUPERUSER NOBYPASSRLS");
    }

    private static void exec(String url, String user, String password, String sql) throws SQLException {
        try (Connection c = DriverManager.getConnection(url, user, password); Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private static String withDatabase(String url, String dbName) {
        String base = url.contains("?") ? url.substring(0, url.indexOf('?')) : url;
        return base.substring(0, base.lastIndexOf('/')) + "/" + dbName;
    }

    private static String required(String name) {
        String v = System.getenv(name);
        if (v == null || v.isBlank()) {
            throw new IllegalStateException(name + " must be set when SP3_TEST_PG_URL is used.");
        }
        return v;
    }
}
