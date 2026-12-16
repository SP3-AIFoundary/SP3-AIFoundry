package com.sp3.foundry.platform.identity.admin;

import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.identity.jwt.AccessTokenService;
import com.sp3.foundry.platform.security.ActorResolver;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * The verified caller of the current request. The tenant is taken only from the verified token (whose tenant the server
 * re-checks against membership on every request), never from a path, query parameter, header or body.
 */
@Component
public class CallerContext {

    private final ActorResolver actors;

    public CallerContext(ActorResolver actors) {
        this.actors = actors;
    }

    public UUID userId() {
        return actors.requireActorId();
    }

    public UUID requireTenantId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof Jwt jwt) {
            String tid = jwt.getClaimAsString(AccessTokenService.CLAIM_TENANT);
            if (tid != null) {
                try {
                    return UUID.fromString(tid);
                } catch (IllegalArgumentException ignored) {
                    // falls through to the refusal below
                }
            }
        }
        throw ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action.");
    }
}
