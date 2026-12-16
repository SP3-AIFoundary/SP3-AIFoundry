package com.sp3.foundry.platform.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.sp3.foundry.platform.identity.invitation.InvitationSender.DeliveryStatus;
import com.sp3.foundry.platform.identity.invitation.InvitationSender.Message;
import com.sp3.foundry.platform.identity.invitation.LocalFileInvitationSender;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalFileInvitationSenderTest {

    private static Message message(UUID id) {
        return new Message(id, "invitee@example.test", "Invitee", "http://localhost/accept?token=abc", Instant.parse("2030-01-01T00:00:00Z"));
    }

    @Test
    @DisplayName("without a configured directory nothing is delivered and the caller is told so")
    void disabledReportsNotDelivered() {
        assertThat(new LocalFileInvitationSender("").send(message(UUID.randomUUID()))).isEqualTo(DeliveryStatus.NOT_DELIVERED);
        assertThat(new LocalFileInvitationSender(null).send(message(UUID.randomUUID()))).isEqualTo(DeliveryStatus.NOT_DELIVERED);
    }

    @Test
    @DisplayName("with a directory the link is written to one owner-only file")
    void writesFile(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        assertThat(new LocalFileInvitationSender(dir.toString()).send(message(id))).isEqualTo(DeliveryStatus.WRITTEN_TO_LOCAL_FILE);
        Path file = dir.resolve("invitation-" + id + ".txt");
        assertThat(Files.readString(file)).contains("To: invitee@example.test").contains("Link: http://localhost/accept?token=abc");
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
            assertThat(Files.getPosixFilePermissions(file)).isEqualTo(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        }
    }

    @Test
    @DisplayName("an existing file is never overwritten")
    void doesNotOverwrite(@TempDir Path dir) {
        UUID id = UUID.randomUUID();
        LocalFileInvitationSender sender = new LocalFileInvitationSender(dir.toString());
        assertThat(sender.send(message(id))).isEqualTo(DeliveryStatus.WRITTEN_TO_LOCAL_FILE);
        assertThat(sender.send(message(id))).isEqualTo(DeliveryStatus.NOT_DELIVERED);
    }
}
