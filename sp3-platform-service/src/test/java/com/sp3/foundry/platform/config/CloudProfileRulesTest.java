package com.sp3.foundry.platform.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class CloudProfileRulesTest {

    private static Map<String, Object> good() {
        Map<String, Object> m = new HashMap<>();
        m.put("sp3.documents.gcs-bucket", "acme-sp3-docs");
        m.put("sp3.identity.invitation-base-url", "https://studio.example.com/accept-invitation");
        m.put("spring.datasource.username", "sp3_app");
        m.put("spring.flyway.user", "sp3_migrator");
        m.put("management.endpoints.web.exposure.include", "health");
        return m;
    }

    private static StandardEnvironment env(Map<String, Object> props, String... profiles) {
        StandardEnvironment e = new StandardEnvironment();
        e.setActiveProfiles(profiles);
        e.getPropertySources().addFirst(new MapPropertySource("test", props));
        return e;
    }

    @Test
    void aSafeSetupHasNoViolations() {
        assertThat(CloudProfileRules.violations(env(good(), "cloud"))).isEmpty();
    }

    @Test
    void reportsEveryDeveloperShortcut() {
        Map<String, Object> m = good();
        m.remove("sp3.documents.gcs-bucket");
        m.put("sp3.documents.local-storage-dir", "local-documents");
        m.put("sp3.identity.local-invitation-dir", "local-invitations");
        m.put("sp3.identity.refresh-cookie-secure", "false");
        m.put("sp3.identity.invitation-base-url", "http://localhost:4201/accept-invitation");
        m.put("springdoc.swagger-ui.enabled", "true");
        m.put("management.endpoints.web.exposure.include", "health,env");
        assertThat(CloudProfileRules.violations(env(m, "cloud"))).hasSize(7);
    }

    @Test
    void theRuntimeUserMustNotBeAnAdministratorOrTheMigrator() {
        Map<String, Object> m = good();
        m.put("spring.datasource.username", "postgres");
        assertThat(CloudProfileRules.violations(env(m, "cloud"))).anyMatch(p -> p.contains("postgres"));
        m.put("spring.datasource.username", "sp3_migrator");
        assertThat(CloudProfileRules.violations(env(m, "cloud"))).anyMatch(p -> p.contains("differ"));
        m.remove("spring.datasource.username");
        assertThat(CloudProfileRules.violations(env(m, "cloud"))).isNotEmpty();
    }

    @Test
    void localAndCloudTogetherAreRefused() {
        assertThat(CloudProfileRules.violations(env(good(), "cloud", "local"))).anyMatch(p -> p.contains("together"));
    }

    @Test
    void messagesNeverContainSettingValues() {
        Map<String, Object> m = good();
        m.put("sp3.documents.local-storage-dir", "VALUE-MUST-NOT-APPEAR");
        m.put("spring.datasource.username", "postgres");
        assertThat(String.join(" ", CloudProfileRules.violations(env(m, "cloud")))).doesNotContain("VALUE-MUST-NOT-APPEAR");
    }
}
