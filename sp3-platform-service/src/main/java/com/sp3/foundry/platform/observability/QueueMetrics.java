package com.sp3.foundry.platform.observability;

import org.springframework.beans.factory.annotation.Autowired;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Metrics for the two background queues (EPIC-12): how many jobs are due, how long the oldest has waited, and how many failed in the
 * last hour. The numbers come from {@code knowledge.queue_statistics()}, which only counts (no tenant or document identifiers). They are
 * read at most once every {@value #REFRESH_SECONDS} seconds however often the gauges are sampled, and a failed read keeps the last
 * values, so monitoring never adds load or errors to the service. Alert on: oldest due age, failures per hour.
 */
@Component
public class QueueMetrics {

    static final long REFRESH_SECONDS = 30;
    private static final Logger log = LoggerFactory.getLogger(QueueMetrics.class);

    /** One reading of the queues. */
    public record Snapshot(long ingestionDue, long ingestionOldestDueSeconds, long ingestionRunning, long ingestionFailedLastHour,
            long indexingDue, long indexingOldestDueSeconds, long indexingFailedLastHour) {
        static final Snapshot EMPTY = new Snapshot(0, 0, 0, 0, 0, 0, 0);
    }

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AtomicReference<Snapshot> last = new AtomicReference<>(Snapshot.EMPTY);
    private volatile Instant readAt = Instant.EPOCH;

    @Autowired
    public QueueMetrics(JdbcClient jdbc, MeterRegistry registry) {
        this(jdbc, registry, Clock.systemUTC());
    }

    QueueMetrics(JdbcClient jdbc, MeterRegistry registry, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
        gauge(registry, "sp3.ingestion.jobs.due", "Ingestion jobs that are due now", s -> s.ingestionDue());
        gauge(registry, "sp3.ingestion.jobs.oldest.due.seconds", "Seconds the longest-waiting due ingestion job has waited", s -> s.ingestionOldestDueSeconds());
        gauge(registry, "sp3.ingestion.jobs.running", "Ingestion jobs being processed", s -> s.ingestionRunning());
        gauge(registry, "sp3.ingestion.jobs.failed.last.hour", "Ingestion jobs that failed for good in the last hour", s -> s.ingestionFailedLastHour());
        gauge(registry, "sp3.indexing.versions.due", "Document versions waiting for embeddings", s -> s.indexingDue());
        gauge(registry, "sp3.indexing.versions.oldest.due.seconds", "Seconds the longest-waiting version has waited for embeddings", s -> s.indexingOldestDueSeconds());
        gauge(registry, "sp3.indexing.versions.failed.last.hour", "Versions whose indexing failed for good in the last hour", s -> s.indexingFailedLastHour());
    }

    private void gauge(MeterRegistry registry, String name, String description, java.util.function.ToLongFunction<Snapshot> value) {
        Gauge.builder(name, this, m -> value.applyAsLong(m.snapshot())).description(description).register(registry);
    }

    /** The latest reading, refreshed when it is older than the refresh time. */
    Snapshot snapshot() {
        Instant now = clock.instant();
        if (Duration.between(readAt, now).getSeconds() >= REFRESH_SECONDS) {
            synchronized (this) {
                if (Duration.between(readAt, now).getSeconds() >= REFRESH_SECONDS) {
                    readAt = now;
                    try {
                        last.set(jdbc.sql("SELECT * FROM knowledge.queue_statistics()")
                                .query((rs, n) -> new Snapshot(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getLong(7)))
                                .single());
                    } catch (RuntimeException e) {
                        log.warn("Queue statistics could not be read: {}", e.getClass().getSimpleName());
                    }
                }
            }
        }
        return last.get();
    }
}
