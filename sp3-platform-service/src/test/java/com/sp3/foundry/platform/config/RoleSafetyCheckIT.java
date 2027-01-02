package com.sp3.foundry.platform.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.sp3.foundry.platform.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Runs the cloud start-up role check against a real PostgreSQL: the owner is refused, the least-privilege runtime role passes. */
class RoleSafetyCheckIT {

    private static final TestDatabase DB = TestDatabase.create();

    @BeforeAll
    static void ownerTable() throws Exception {
        try (Connection c = DriverManager.getConnection(DB.jdbcUrl(), DB.adminUser(), DB.adminPassword()); Statement st = c.createStatement()) {
            st.execute("CREATE SCHEMA platform");
            st.execute("CREATE TABLE platform.probe (id int)");
        }
    }

    @Test
    void theSchemaOwnerIsRefused() {
        JdbcClient asOwner = JdbcClient.create(new DriverManagerDataSource(DB.jdbcUrl(), DB.adminUser(), DB.adminPassword()));
        assertThat(RoleSafetyCheck.violations(asOwner)).anyMatch(p -> p.contains("owns 1 table"));
    }

    @Test
    void theRuntimeRoleIsAccepted() {
        JdbcClient asApp = JdbcClient.create(new DriverManagerDataSource(DB.jdbcUrl(), DB.appRole(), DB.appPassword()));
        assertThat(RoleSafetyCheck.violations(asApp)).isEmpty();
    }
}
