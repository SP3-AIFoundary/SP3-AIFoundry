package com.sp3.foundry.platform.security;

import com.sp3.foundry.platform.common.error.ApiException;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Resolves the acting platform administrator from the verified authentication (never from the request body or a header).
 *
 * <p>ASSUMPTION pending EPIC-02: the token subject (JWT {@code sub}) is the platform user's UUID in
 * {@code identity.users}. If a principal has no UUID subject, the request is refused because an audited
 * administrative action needs an identifiable actor.
 */
@Component
public class ActorResolver {

    public UUID requireActorId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth.getName() == null) {
            throw ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action.");
        }
        try {
            return UUID.fromString(auth.getName());
        } catch (IllegalArgumentException e) {
            throw ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action.");
        }
    }
}
