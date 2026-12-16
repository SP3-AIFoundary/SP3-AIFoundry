package com.sp3.foundry.platform.aimodel;

import com.sp3.foundry.platform.common.error.ApiException;
import java.util.regex.Pattern;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Accepts only the NAME of a secret, never a value (decision B-02). The database enforces the same two formats; this
 * check exists to give a clear message and to refuse the environment-variable scheme outside the local profile.
 * Error messages never repeat what was submitted, because a mistaken submission may be the secret itself.
 */
@Component
public class SecretReferencePolicy {

    static final Pattern SECRET_MANAGER = Pattern.compile(
            "^projects/([a-z][a-z0-9-]{4,28}[a-z0-9]|[0-9]{1,20})/secrets/[A-Za-z0-9_-]{1,255}(/versions/([0-9]+|latest))?$");
    static final Pattern ENVIRONMENT = Pattern.compile("^env:[A-Z][A-Z0-9_]{0,99}$");

    public enum Scheme { SECRET_MANAGER, ENVIRONMENT }

    private final boolean localProfile;

    public SecretReferencePolicy(Environment environment) {
        this.localProfile = environment.acceptsProfiles(Profiles.of("local"));
    }

    /** Returns the scheme of an acceptable reference or throws a 400 that does not echo the input. */
    public Scheme validate(String reference) {
        String value = reference == null ? "" : reference.trim();
        if (value.isEmpty() || value.length() > 500) {
            throw ApiException.validation("secretReference", "Must be the name of a secret, not the secret itself.");
        }
        if (SECRET_MANAGER.matcher(value).matches()) {
            return Scheme.SECRET_MANAGER;
        }
        if (ENVIRONMENT.matcher(value).matches()) {
            if (!localProfile) {
                throw ApiException.validation("secretReference",
                        "An environment-variable reference is only allowed in local development. Use a Secret Manager resource name.");
            }
            return Scheme.ENVIRONMENT;
        }
        throw ApiException.validation("secretReference",
                "Must be a Secret Manager resource name (projects/<project>/secrets/<name>[/versions/<n|latest>]), "
                        + "or env:<NAME> in local development. Never paste the secret itself.");
    }

    public String normalise(String reference) {
        return reference.trim();
    }
}
