package com.sp3.foundry.platform.identity;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Identity settings (EPIC-02, decisions A-01..A-12). Every value is configurable; the defaults are the approved
 * proposals, not requirements taken from the product documents. Secrets (the signing key) are NOT part of this
 * class: they come only from the environment (see {@code SigningKeyLoader}).
 */
@ConfigurationProperties(prefix = "sp3.identity")
public record IdentityProperties(
        @DefaultValue("sp3-platform-service") String issuer,
        @DefaultValue("PT15M") Duration accessTokenTtl,
        @DefaultValue("PT8H") Duration refreshIdleTtl,
        @DefaultValue("P7D") Duration refreshAbsoluteTtl,
        @DefaultValue("P7D") Duration invitationTtl,
        @DefaultValue("5") int maxFailedLogins,
        @DefaultValue("PT15M") Duration lockoutDuration,
        @DefaultValue("12") int passwordMinLength,
        /** False only for plain-HTTP local development; always true elsewhere. */
        @DefaultValue("true") boolean refreshCookieSecure,
        @DefaultValue("http://localhost:4200/accept-invitation") String invitationBaseUrl,
        /** Directory for the local-development invitation sender. Empty = disabled. */
        @DefaultValue("") String localInvitationDir) {}
