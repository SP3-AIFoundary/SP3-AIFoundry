package com.sp3.foundry.platform.observability;

import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Switches the metrics export to Google Cloud OFF unless a profile or the environment switches it on (EPIC-12, decision G-06).
 * The OTLP registry is on the class path; without this default it would try to push to localhost every minute on a developer machine
 * and in every test. It is a LOWEST-precedence default, so {@code application-cloud.properties} or an environment variable wins.
 */
public class MetricsDefaultsPostProcessor implements EnvironmentPostProcessor {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        environment.getPropertySources().addLast(new MapPropertySource("sp3MetricsDefaults", Map.of("management.otlp.metrics.export.enabled", "false")));
    }
}
