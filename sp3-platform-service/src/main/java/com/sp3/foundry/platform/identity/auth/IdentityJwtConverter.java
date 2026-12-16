package com.sp3.foundry.platform.identity.auth;

import com.sp3.foundry.platform.identity.jwt.AccessTokenService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * Turns a cryptographically valid token into an authenticated principal ONLY if the user and tenant are still valid
 * in the database. Authorities come from the database (permission codes, role codes), never from token claims.
 */
@Component
public class IdentityJwtConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    /** Held by a user who must change the password first; it grants nothing else. */
    public static final String PASSWORD_CHANGE_REQUIRED = "PASSWORD_CHANGE_REQUIRED";

    private final IdentityReadService identity;

    public IdentityJwtConverter(IdentityReadService identity) {
        this.identity = identity;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        UUID userId = uuid(jwt.getSubject());
        String tenantClaim = jwt.getClaimAsString(AccessTokenService.CLAIM_TENANT);
        UUID tenantId = tenantClaim == null ? null : uuid(tenantClaim);
        AccessContext ctx = identity.load(userId, tenantId)
                .orElseThrow(() -> new InvalidBearerTokenException("The session is no longer valid."));

        List<GrantedAuthority> authorities = new ArrayList<>();
        if (ctx.mustChangePassword()) {
            authorities.add(new SimpleGrantedAuthority(PASSWORD_CHANGE_REQUIRED));
        }
        ctx.permissions().forEach(p -> authorities.add(new SimpleGrantedAuthority(p)));
        ctx.roles().forEach(r -> authorities.add(new SimpleGrantedAuthority("ROLE_" + r)));
        return new JwtAuthenticationToken(jwt, authorities, userId.toString());
    }

    private static UUID uuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException e) {
            throw new InvalidBearerTokenException("The token subject is invalid.");
        }
    }
}
