package com.sp3.foundry.platform.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sp3.foundry.platform.common.gcp.GcpException;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Runs the adapter against a small fake of the Cloud Storage JSON API (no Google account needed). */
class GcsDocumentStorageTest {

    private HttpServer server;
    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    private volatile String lastAuth;
    private volatile int forceStatus = 0;
    private GcsDocumentStorage storage;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            lastAuth = ex.getRequestHeaders().getFirst("Authorization");
            String path = ex.getRequestURI().getRawPath();
            String query = ex.getRequestURI().getRawQuery() == null ? "" : ex.getRequestURI().getRawQuery();
            int status = 200;
            byte[] out = new byte[0];
            if (forceStatus != 0) {
                status = forceStatus;
            } else if (ex.getRequestMethod().equals("POST") && path.equals("/upload/storage/v1/b/docs-bucket/o")) {
                String name = URLDecoder.decode(query.replaceAll(".*name=([^&]*).*", "$1"), StandardCharsets.UTF_8);
                if (!query.contains("ifGenerationMatch=0") || objects.containsKey(name)) {
                    status = 412;
                } else {
                    objects.put(name, ex.getRequestBody().readAllBytes());
                }
            } else if (path.startsWith("/storage/v1/b/docs-bucket/o/")) {
                String name = URLDecoder.decode(path.substring("/storage/v1/b/docs-bucket/o/".length()), StandardCharsets.UTF_8);
                byte[] data = objects.get(name);
                switch (ex.getRequestMethod()) {
                    case "GET" -> { if (data == null) status = 404; else out = data; }
                    case "DELETE" -> { if (data == null) status = 404; else { objects.remove(name); status = 204; } }
                    default -> status = 405;
                }
            } else {
                status = 404;
            }
            ex.sendResponseHeaders(status, status == 204 ? -1 : out.length == 0 ? -1 : out.length);
            if (out.length > 0) ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        storage = new GcsDocumentStorage("docs-bucket", "http://127.0.0.1:" + server.getAddress().getPort(), () -> "test-token", Duration.ofSeconds(5));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static String sha256(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    @Test
    void storesReadsAndDeletesUnderATenantScopedRandomKey() throws Exception {
        UUID tenant = UUID.randomUUID();
        byte[] data = "hello documents".getBytes(StandardCharsets.UTF_8);
        StoredObject stored = storage.put(tenant, new ByteArrayInputStream(data), 1024);
        assertThat(stored.objectKey()).matches("tenants/" + tenant + "/[0-9a-f-]{36}");
        assertThat(stored.sizeBytes()).isEqualTo(data.length);
        assertThat(stored.sha256()).isEqualTo(sha256(data));
        assertThat(lastAuth).isEqualTo("Bearer test-token");
        assertThat(objects).containsKey(stored.objectKey());

        try (var in = storage.open(stored.objectKey())) {
            assertThat(in.readAllBytes()).isEqualTo(data);
        }
        storage.delete(stored.objectKey());
        assertThat(objects).isEmpty();
        storage.delete(stored.objectKey()); // a missing object is not an error
    }

    @Test
    void refusesTooLargeContentWithoutUploading() {
        byte[] data = new byte[100];
        assertThatThrownBy(() -> storage.put(UUID.randomUUID(), new ByteArrayInputStream(data), 50)).isInstanceOf(StorageTooLargeException.class);
        assertThat(objects).isEmpty();
    }

    @Test
    void refusesInvalidKeysBeforeAnyRequest() {
        for (String key : new String[] {null, "", "../etc/passwd", "tenants/x/y", "tenants/" + UUID.randomUUID() + "/../../x"}) {
            assertThatThrownBy(() -> storage.open(key)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> storage.delete(key)).isInstanceOf(IOException.class);
        }
    }

    @Test
    void reportsGoogleErrorsWithoutBodies() throws Exception {
        StoredObject stored = storage.put(UUID.randomUUID(), new ByteArrayInputStream(new byte[] {1}), 10);
        forceStatus = 500;
        assertThatThrownBy(() -> storage.put(UUID.randomUUID(), new ByteArrayInputStream(new byte[] {1}), 10)).isInstanceOf(IOException.class).hasMessageContaining("500");
        assertThatThrownBy(() -> storage.open(stored.objectKey())).isInstanceOf(IOException.class).hasMessageContaining("500");
        assertThatThrownBy(() -> storage.delete(stored.objectKey())).isInstanceOf(IOException.class).hasMessageContaining("500");
    }

    @Test
    void aMissingTokenBecomesAnIoErrorAndNothingIsSent() {
        GcsDocumentStorage noToken = new GcsDocumentStorage("docs-bucket", "http://127.0.0.1:" + server.getAddress().getPort(),
                () -> { throw new GcpException("no token"); }, Duration.ofSeconds(5));
        assertThatThrownBy(() -> noToken.put(UUID.randomUUID(), new ByteArrayInputStream(new byte[] {1}), 10)).isInstanceOf(IOException.class);
        assertThat(objects).isEmpty();
    }

    @Test
    void rejectsAnInvalidBucketName() {
        assertThatThrownBy(() -> new GcsDocumentStorage("Bad Bucket!", "http://x", () -> "t", Duration.ofSeconds(1))).isInstanceOf(IllegalArgumentException.class);
    }
}
