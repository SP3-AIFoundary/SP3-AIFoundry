package com.sp3.foundry.platform.identity.jwt;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Says at startup whether sign-in is enabled. Logs only the state, never a path or key content. */
@Component
class SigningKeyStatusLogger implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SigningKeyStatusLogger.class);

    private final Environment env;

    SigningKeyStatusLogger(Environment env) {
        this.env = env;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (IdentityKeyCondition.isConfigured(env)) {
            log.info("Sign-in is ENABLED: a token signing key was supplied by the environment.");
        } else {
            log.warn("Sign-in is DISABLED: neither {} nor {} is set in the environment of this process, so every login "
                    + "returns 503 AUTH_NOT_CONFIGURED. If you start the service from an IDE, add the variable to the run "
                    + "configuration; variables set in another terminal are not inherited.",
                    IdentityKeyCondition.KEY_FILE, IdentityKeyCondition.KEY_PEM);
        }
    }
}
