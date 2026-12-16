package com.sp3.foundry.platform.identity.jwt;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

/** True when a token signing key is supplied through the environment (SP3_JWT_PRIVATE_KEY_FILE or SP3_JWT_PRIVATE_KEY). */
public class IdentityKeyCondition implements Condition {

    public static final String KEY_FILE = "SP3_JWT_PRIVATE_KEY_FILE";
    public static final String KEY_PEM = "SP3_JWT_PRIVATE_KEY";

    public static boolean isConfigured(Environment env) {
        return StringUtils.hasText(env.getProperty(KEY_FILE)) || StringUtils.hasText(env.getProperty(KEY_PEM));
    }

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return isConfigured(context.getEnvironment());
    }
}
