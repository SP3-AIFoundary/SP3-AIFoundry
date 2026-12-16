package com.sp3.foundry.platform.identity.invitation;

import com.sp3.foundry.platform.identity.IdentityProperties;
import com.sp3.foundry.platform.identity.TokenHasher;
import com.sp3.foundry.platform.identity.data.InvitationRepository;
import com.sp3.foundry.platform.identity.invitation.InvitationSender.DeliveryStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates invitations and delivers them. The row is created inside the caller's transaction (any earlier open invitation
 * of the same user and tenant is revoked first, so only the newest link works); delivery happens AFTER the transaction
 * has committed, so a link is never sent for an invitation that was rolled back.
 */
@Component
public class InvitationService {

    private static final Logger log = LoggerFactory.getLogger(InvitationService.class);

    /** The plain token only lives here, long enough to be delivered. It is never persisted, logged or returned by an API. */
    public record Issued(UUID invitationId, String token, Instant expiresAt) {}

    private final InvitationRepository invitations;
    private final InvitationSender sender;
    private final IdentityProperties properties;
    private final Clock clock;

    public InvitationService(InvitationRepository invitations, InvitationSender sender, IdentityProperties properties,
                             Clock clock) {
        this.invitations = invitations;
        this.sender = sender;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Issued issue(UUID userId, UUID tenantId, UUID createdBy) {
        Instant now = clock.instant();
        invitations.revokePending(userId, tenantId, now);
        String token = TokenHasher.newSecret();
        Instant expiresAt = now.plus(properties.invitationTtl());
        UUID id = invitations.insertPending(userId, tenantId, TokenHasher.hash(token), expiresAt, createdBy);
        return new Issued(id, token, expiresAt);
    }

    /** Call after the transaction committed. Never throws: a failed delivery is reported as NOT_DELIVERED. */
    public DeliveryStatus deliver(Issued issued, String recipientEmail, String recipientName) {
        String base = properties.invitationBaseUrl();
        String link = base + (base.contains("?") ? "&" : "?") + "token=" + issued.token();
        try {
            return sender.send(new InvitationSender.Message(issued.invitationId(), recipientEmail, recipientName, link,
                    issued.expiresAt()));
        } catch (RuntimeException e) {
            log.warn("Invitation delivery failed invitationId={}", issued.invitationId());
            return DeliveryStatus.NOT_DELIVERED;
        }
    }
}
