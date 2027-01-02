package com.sp3.foundry.platform.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class MetricsDefaultsPostProcessorTest {

    private static final String KEY = "management.otlp.metrics.export.enabled";

    @Test
    void exportIsOffByDefault() {
        StandardEnvironment env = new StandardEnvironment();
        new MetricsDefaultsPostProcessor().postProcessEnvironment(env, null);
        assertThat(env.getProperty(KEY)).isEqualTo("false");
    }

    @Test
    void aProfileOrEnvironmentSettingWins() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("cloud", Map.of(KEY, "true")));
        new MetricsDefaultsPostProcessor().postProcessEnvironment(env, null);
        assertThat(env.getProperty(KEY)).isEqualTo("true");
    }
}
