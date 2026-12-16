package com.sp3.foundry.platform.aimodel.gateway;

import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/** Resolves {@code env:NAME} from the process environment. Works only in the {@code local} profile. */
@Component
public class EnvSecretResolver implements SecretResolver {

    private final Environment environment;
    private final Function<String, String> lookup;

    @Autowired
    public EnvSecretResolver(Environment environment) {
        this(environment, System::getenv);
    }

    EnvSecretResolver(Environment environment, Function<String, String> lookup) {
        this.environment = environment;
        this.lookup = lookup;
    }

    @Override
    public boolean supports(String reference) {
        return reference != null && reference.startsWith("env:");
    }

    @Override
    public Credential resolve(String reference) {
        if (!supports(reference) || !environment.acceptsProfiles(Profiles.of("local"))) {
            throw new GatewayException(GatewayErrorCode.SECRET_UNAVAILABLE);
        }
        String value = lookup.apply(reference.substring("env:".length()));
        if (value == null || value.isBlank()) {
            throw new GatewayException(GatewayErrorCode.SECRET_UNAVAILABLE);
        }
        return new Credential(value);
    }
}
