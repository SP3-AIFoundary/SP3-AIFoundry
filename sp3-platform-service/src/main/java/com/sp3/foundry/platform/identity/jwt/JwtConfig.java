package com.sp3.foundry.platform.identity.jwt;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.sp3.foundry.platform.identity.IdentityProperties;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.Base64;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * Real token signing and verification, active only when a signing key is supplied (EPIC-02, decision A-01).
 * Without a key the deny-all decoder from EPIC-01 stays in force and every token is rejected.
 */
@Configuration
@Conditional(IdentityKeyCondition.class)
class JwtConfig {

    @Bean
    SigningKeyLoader.Keys signingKeys(Environment env) {
        return SigningKeyLoader.load(env);
    }

    record KeyId(String value) {}

    @Bean
    KeyId signingKeyId(SigningKeyLoader.Keys keys) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(keys.publicKey().getEncoded());
            return new KeyId(Base64.getUrlEncoder().withoutPadding().encodeToString(digest).substring(0, 16));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Bean
    JwtDecoder identityJwtDecoder(SigningKeyLoader.Keys keys, IdentityProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(keys.publicKey())
                .signatureAlgorithm(SignatureAlgorithm.RS256)
                .build();
        OAuth2TokenValidator<Jwt> accessOnly = jwt -> AccessTokenService.USE_ACCESS.equals(jwt.getClaimAsString(AccessTokenService.CLAIM_USE))
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Not an access token.", null));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(properties.issuer()), accessOnly));
        return decoder;
    }

    @Bean
    JwtEncoder identityJwtEncoder(SigningKeyLoader.Keys keys, KeyId signingKeyId) {
        RSAKey jwk = new RSAKey.Builder(keys.publicKey()).privateKey(keys.privateKey()).keyID(signingKeyId.value()).build();
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(jwk)));
    }

    @Bean
    AccessTokenService accessTokenService(JwtEncoder identityJwtEncoder, IdentityProperties properties, Clock clock,
                                          KeyId signingKeyId) {
        return new AccessTokenService(identityJwtEncoder, properties, clock, signingKeyId.value());
    }
}
