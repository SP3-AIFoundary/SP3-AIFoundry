package com.sp3.foundry.platform.config;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Stops the service from starting in the cloud with an unsafe setup (EPIC-12). Runs after the database migration, because the role
 * check looks at the tables. The error lists what is wrong, never the value of any setting.
 */
@Component
@Profile("cloud")
class CloudStartupGuard implements ApplicationRunner {

    private final Environment environment;
    private final JdbcClient jdbc;

    CloudStartupGuard(Environment environment, JdbcClient jdbc) {
        this.environment = environment;
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<String> problems = new ArrayList<>(CloudProfileRules.violations(environment));
        problems.addAll(RoleSafetyCheck.violations(jdbc));
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Refusing to start with the 'cloud' profile:\n - " + String.join("\n - ", problems));
        }
    }
}
