package com.sp3.foundry.platform.document;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Stores files below one folder on the local disk. Only for the 'local' profile (checked where the bean is created).
 * The folder must lie outside the web root; the service never serves it. Every key is validated against a strict
 * pattern and resolved under the root, so a manipulated key cannot reach any other path.
 */
final class LocalDiskDocumentStorage implements DocumentStorage {

    private static final Pattern KEY = Pattern.compile("^tenants/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    private final Path root;

    LocalDiskDocumentStorage(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public StoredObject put(UUID tenantId, InputStream content, long maxBytes) throws IOException {
        Path tenantDir = root.resolve("tenants").resolve(tenantId.toString());
        Files.createDirectories(tenantDir);
        String name = UUID.randomUUID().toString();
        Path temp = Files.createTempFile(tenantDir, "upload-", ".part");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long size = 0;
            byte[] buffer = new byte[64 * 1024];
            try (OutputStream out = Files.newOutputStream(temp)) {
                int n;
                while ((n = content.read(buffer)) != -1) {
                    size += n;
                    if (size > maxBytes) {
                        throw new StorageTooLargeException(maxBytes);
                    }
                    digest.update(buffer, 0, n);
                    out.write(buffer, 0, n);
                }
            }
            Files.move(temp, tenantDir.resolve(name), StandardCopyOption.ATOMIC_MOVE);
            return new StoredObject("tenants/" + tenantId + "/" + name, size, HexFormat.of().formatHex(digest.digest()));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Override
    public InputStream open(String objectKey) throws IOException {
        return Files.newInputStream(resolve(objectKey));
    }

    @Override
    public void delete(String objectKey) throws IOException {
        try {
            Files.deleteIfExists(resolve(objectKey));
        } catch (NoSuchFileException ignored) {
            // already gone
        }
    }

    private Path resolve(String objectKey) throws IOException {
        if (objectKey == null || !KEY.matcher(objectKey).matches()) {
            throw new IOException("Invalid object key");
        }
        Path path = root.resolve(objectKey).normalize();
        if (!path.startsWith(root)) {
            throw new IOException("Invalid object key");
        }
        return path;
    }
}
