package com.sp3.foundry.platform.aimodel.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

class EnvSecretResolverTest {

    private static StandardEnvironment env(String... profiles) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.setActiveProfiles(profiles);
        return environment;
    }

    private static final Map<String, String> VARS = Map.of("DEMO_KEY", "value-1", "EMPTY_KEY", " ");

    @Test
    void resolvesInLocalProfile() {
        EnvSecretResolver resolver = new EnvSecretResolver(env("local"), VARS::get);
        assertThat(resolver.supports("env:DEMO_KEY")).isTrue();
        assertThat(resolver.resolve("env:DEMO_KEY").reveal()).isEqualTo("value-1");
        assertThat(resolver.resolve("env:DEMO_KEY").toString()).doesNotContain("value-1");
    }

    @Test
    void refusedOutsideLocalProfile() {
        EnvSecretResolver resolver = new EnvSecretResolver(env("prod"), VARS::get);
        assertThatThrownBy(() -> resolver.resolve("env:DEMO_KEY"))
                .isInstanceOfSatisfying(GatewayException.class,
                        e -> assertThat(e.code()).isEqualTo(GatewayErrorCode.SECRET_UNAVAILABLE));
    }

    @Test
    void missingOrBlankVariableIsUnavailableAndNeverEchoed() {
        EnvSecretResolver resolver = new EnvSecretResolver(env("local"), VARS::get);
        for (String ref : new String[] {"env:NOPE", "env:EMPTY_KEY"}) {
            assertThatThrownBy(() -> resolver.resolve(ref))
                    .isInstanceOfSatisfying(GatewayException.class,
                            e -> assertThat(e.getMessage()).doesNotContain("NOPE").doesNotContain("EMPTY_KEY"));
        }
    }
}
