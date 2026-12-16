package com.sp3.foundry.platform.identity.jwt;

import com.sp3.foundry.platform.identity.IdentityProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

/**
 * Issues short-lived access tokens. The token carries identity only (subject, optional active tenant, expiry);
 * roles and permissions are NEVER put in the token: they are loaded from the database on every request.
 */
public class AccessTokenService {

    public static final String CLAIM_TENANT = "tid";
    public static final String CLAIM_USE = "token_use";
    public static final String USE_ACCESS = "access";

    public record IssuedToken(String value, long expiresInSeconds) {}

    private final JwtEncoder encoder;
    private final IdentityProperties properties;
    private final Clock clock;
    private final String keyId;

    public AccessTokenService(JwtEncoder encoder, IdentityProperties properties, Clock clock, String keyId) {
        this.encoder = encoder;
        this.properties = properties;
        this.clock = clock;
        this.keyId = keyId;
    }

    public IssuedToken issue(UUID userId, UUID tenantId) {
        Instant now = clock.instant();
        Instant expiry = now.plus(properties.accessTokenTtl());
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .subject(userId.toString())
                .issuedAt(now)
                .expiresAt(expiry)
                .id(UUID.randomUUID().toString())
                .claim(CLAIM_USE, USE_ACCESS);
        if (tenantId != null) {
            claims.claim(CLAIM_TENANT, tenantId.toString());
        }
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build();
        String value = encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
        return new IssuedToken(value, properties.accessTokenTtl().toSeconds());
    }
}
