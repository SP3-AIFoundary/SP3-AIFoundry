package com.sp3.foundry.platform.governance;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.stereotype.Component;

/**
 * Lets only ONE instance run a piece of work at a time (EPIC-12): with several worker instances every one of them fires the same daily
 * schedule, and the retention purge must not run twice at once. Uses a PostgreSQL session-level advisory lock held on a dedicated
 * connection for the duration of the work. If the instance dies, the database drops the lock when the connection ends, so it can never
 * stay stuck. The lock holds no data and needs no table or grant.
 */
@Component
public class AdvisoryLock {

    private final DataSource dataSource;

    public AdvisoryLock(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** Runs {@code work} if the lock with this key is free; returns false, without running it, when another session holds it. */
    public boolean tryRun(long key, Runnable work) {
        try (Connection connection = dataSource.getConnection()) {
            if (!scalar(connection, "SELECT pg_try_advisory_lock(?)", key)) {
                return false;
            }
            try {
                work.run();
            } finally {
                scalar(connection, "SELECT pg_advisory_unlock(?)", key);
            }
            return true;
        } catch (SQLException e) {
            throw new IllegalStateException("The advisory lock could not be used: " + e.getSQLState(), e);
        }
    }

    private static boolean scalar(Connection connection, String sql, long key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, key);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }
}
