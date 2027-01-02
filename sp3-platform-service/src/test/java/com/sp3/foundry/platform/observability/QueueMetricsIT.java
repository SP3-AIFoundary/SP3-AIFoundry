package com.sp3.foundry.platform.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.sp3.foundry.platform.testsupport.TestDatabase;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** The queue gauges read through V32 as the real runtime role. */
class QueueMetricsIT {

    private static TestDatabase db;

    @BeforeAll
    static void migrate() {
        db = TestDatabase.create();
        Flyway.configure().dataSource(db.jdbcUrl(), db.adminUser(), db.adminPassword())
                .placeholders(Map.of("app_role", db.appRole())).locations("classpath:db/migration").load().migrate();
    }

    private static JdbcClient app() {
        return JdbcClient.create(new DriverManagerDataSource(db.jdbcUrl(), db.appRole(), db.appPassword()));
    }

    @Test
    void registersTheQueueGaugesAndReadsZerosOnAnEmptyDatabase() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new QueueMetrics(app(), registry);
        for (String name : new String[] {"sp3.ingestion.jobs.due", "sp3.ingestion.jobs.oldest.due.seconds", "sp3.ingestion.jobs.running",
                "sp3.ingestion.jobs.failed.last.hour", "sp3.indexing.versions.due", "sp3.indexing.versions.oldest.due.seconds",
                "sp3.indexing.versions.failed.last.hour"}) {
            assertThat(registry.get(name).gauge().value()).as(name).isEqualTo(0.0);
        }
    }

    @Test
    void theFunctionIsCallableByTheRuntimeRoleOnly() throws Exception {
        assertThat(app().sql("SELECT count(*) FROM knowledge.queue_statistics()").query(Long.class).single()).isEqualTo(1L);
        assertThat(app().sql("SELECT has_function_privilege('public', 'knowledge.queue_statistics()', 'EXECUTE')").query(Boolean.class).single()).isFalse();
    }

    @Test
    void aFailedReadKeepsTheLastValuesAndNeverThrows() {
        JdbcClient broken = JdbcClient.create(new DriverManagerDataSource(db.jdbcUrl(), db.appRole(), "wrong-password"));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new QueueMetrics(broken, registry);
        assertThat(registry.get("sp3.ingestion.jobs.due").gauge().value()).isEqualTo(0.0);
    }
}
