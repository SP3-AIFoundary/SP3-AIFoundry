package com.sp3.foundry.platform.identity.invitation;

import java.time.Instant;
import java.util.UUID;

/**
 * Delivers an invitation link to the invitee. No e-mail provider has been chosen yet (open decision), so the only
 * implementation is a local-development sender that writes the link to a protected local file. A real e-mail sender
 * replaces it by registering its own bean of this type. The link is a secret: it is never logged or returned by an API.
 */
public interface InvitationSender {

    enum DeliveryStatus {
        /** The link was written to the local-development folder (no e-mail was sent). */
        WRITTEN_TO_LOCAL_FILE,
        /** Nothing was delivered. The invitation exists; send a new one once delivery is configured. */
        NOT_DELIVERED
    }

    record Message(UUID invitationId, String recipientEmail, String recipientName, String link, Instant expiresAt) {}

    DeliveryStatus send(Message message);
}
