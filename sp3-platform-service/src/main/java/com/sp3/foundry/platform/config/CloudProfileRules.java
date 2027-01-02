package com.sp3.foundry.platform.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.util.StringUtils;

/**
 * Settings that must hold when the service runs with the {@code cloud} profile (EPIC-12). The service refuses to start otherwise,
 * so a deployment cannot silently run with a developer shortcut. The rules only read configuration; they never print a value of a
 * setting, because some settings hold secrets.
 */
public final class CloudProfileRules {

    private static final Set<String> ALLOWED_ENDPOINTS = Set.of("health", "info");

    private CloudProfileRules() {}

    public static List<String> violations(Environment env) {
        List<String> problems = new ArrayList<>();
        if (env.acceptsProfiles(Profiles.of("local"))) {
            problems.add("The 'local' and 'cloud' profiles must not be active together.");
        }
        if (!StringUtils.hasText(env.getProperty("sp3.documents.gcs-bucket"))) {
            problems.add("sp3.documents.gcs-bucket must name the Cloud Storage bucket for documents.");
        }
        if (StringUtils.hasText(env.getProperty("sp3.documents.local-storage-dir"))) {
            problems.add("sp3.documents.local-storage-dir must be empty.");
        }
        if (StringUtils.hasText(env.getProperty("sp3.identity.local-invitation-dir"))) {
            problems.add("sp3.identity.local-invitation-dir must be empty (invitation links are never written to files in the cloud).");
        }
        if (!env.getProperty("sp3.identity.refresh-cookie-secure", Boolean.class, true)) {
            problems.add("sp3.identity.refresh-cookie-secure must not be false.");
        }
        String invitationBase = env.getProperty("sp3.identity.invitation-base-url", "");
        if (!invitationBase.startsWith("https://")) {
            problems.add("sp3.identity.invitation-base-url must be an https:// address.");
        }
        if (env.getProperty("springdoc.api-docs.enabled", Boolean.class, false)
                || env.getProperty("springdoc.swagger-ui.enabled", Boolean.class, false)
                || env.getProperty("sp3.security.permit-api-docs", Boolean.class, false)) {
            problems.add("API documentation must not be enabled.");
        }
        String user = env.getProperty("spring.datasource.username", "");
        if (!StringUtils.hasText(user) || user.equalsIgnoreCase("postgres")) {
            problems.add("The runtime database user must be set and must not be the administrator 'postgres'.");
        }
        if (user.equals(env.getProperty("spring.flyway.user", ""))) {
            problems.add("The runtime database user must differ from the migration user.");
        }
        String exposed = env.getProperty("management.endpoints.web.exposure.include", "");
        for (String endpoint : exposed.split(",")) {
            String name = endpoint.strip();
            if (!name.isEmpty() && !ALLOWED_ENDPOINTS.contains(name)) {
                problems.add("Only the management endpoints 'health' and 'info' may be exposed.");
                break;
            }
        }
        return problems;
    }
}
