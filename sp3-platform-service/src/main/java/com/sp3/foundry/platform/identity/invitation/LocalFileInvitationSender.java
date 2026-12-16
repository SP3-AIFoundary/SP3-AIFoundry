package com.sp3.foundry.platform.identity.invitation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Local-development sender: writes one owner-readable text file per invitation into the configured directory.
 * Disabled (reports NOT_DELIVERED) when the directory is blank. The file content is never logged.
 */
public class LocalFileInvitationSender implements InvitationSender {

    private static final Logger log = LoggerFactory.getLogger(LocalFileInvitationSender.class);

    private final Path directory;

    public LocalFileInvitationSender(String directory) {
        this.directory = directory == null || directory.isBlank() ? null : Path.of(directory.trim());
    }

    @Override
    public DeliveryStatus send(Message message) {
        if (directory == null) {
            return DeliveryStatus.NOT_DELIVERED;
        }
        try {
            Files.createDirectories(directory);
            Path file = directory.resolve("invitation-" + message.invitationId() + ".txt");
            createOwnerOnly(file);
            String content = "To: " + message.recipientEmail() + "\n"
                    + "Name: " + message.recipientName() + "\n"
                    + "Expires: " + message.expiresAt() + "\n"
                    + "Link: " + message.link() + "\n";
            Files.writeString(file, content, StandardCharsets.UTF_8, StandardOpenOption.WRITE);
            return DeliveryStatus.WRITTEN_TO_LOCAL_FILE;
        } catch (IOException | RuntimeException e) {
            log.warn("Local invitation file could not be written invitationId={}", message.invitationId());
            return DeliveryStatus.NOT_DELIVERED;
        }
    }

    private static void createOwnerOnly(Path file) throws IOException {
        try {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } catch (UnsupportedOperationException notPosix) {
            Files.createFile(file); // e.g. Windows: the user profile ACLs apply
        }
    }
}
