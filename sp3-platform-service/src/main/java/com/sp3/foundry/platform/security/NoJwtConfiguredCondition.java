package com.sp3.foundry.platform.security;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

/** True when no JWT verification source (issuer, JWK set, public key or the service's own signing key) has been configured. */
class NoJwtConfiguredCondition implements Condition {

    private static final String[] KEYS = {
        "spring.security.oauth2.resourceserver.jwt.issuer-uri",
        "spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
        "spring.security.oauth2.resourceserver.jwt.public-key-location",
        // EPIC-02: the service's own signing key (see identity.jwt.JwtConfig)
        "SP3_JWT_PRIVATE_KEY_FILE",
        "SP3_JWT_PRIVATE_KEY"
    };

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        for (String key : KEYS) {
            if (StringUtils.hasText(context.getEnvironment().getProperty(key))) {
                return false;
            }
        }
        return true;
    }
}
