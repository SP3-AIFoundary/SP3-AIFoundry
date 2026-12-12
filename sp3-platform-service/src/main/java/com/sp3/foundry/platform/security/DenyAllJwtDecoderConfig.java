package com.sp3.foundry.platform.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/**
 * Secure default until EPIC-02 provides a real identity provider: every bearer token is rejected, so every
 * protected endpoint answers 401. This is intentionally NOT a temporary login mechanism.
 *
 * <p>It is active only when no issuer-uri / jwk-set-uri / public-key-location is configured. Once EPIC-02
 * configures one of them, Spring Boot builds the real decoder and this bean disappears.
 */
@Configuration
@Conditional(NoJwtConfiguredCondition.class)
class DenyAllJwtDecoderConfig {

    @Bean
    JwtDecoder denyAllJwtDecoder() {
        return token -> {
            throw new BadJwtException("No identity provider is configured for this service.");
        };
    }
}
