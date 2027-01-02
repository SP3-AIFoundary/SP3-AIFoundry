package com.sp3.foundry.platform.document;

import com.sp3.foundry.platform.common.gcp.GcpException;
import com.sp3.foundry.platform.common.gcp.GoogleAccessTokenProvider;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Stores the original files in one Cloud Storage bucket (EPIC-12, decision G-09). Object names are the same random, tenant-scoped keys as
 * on local disk ({@code tenants/<tenant id>/<random>}); a name is never derived from a file name and every key is checked against a strict
 * pattern before it is used. The bucket must have public access prevention and uniform bucket-level access turned on (Terraform does this).
 * The file is first counted and hashed into a temporary file, then uploaded with a known length and "only if it does not exist yet".
 * Calls use the Cloud Storage JSON API with the token of the service account; no key file is involved.
 */
final class GcsDocumentStorage implements DocumentStorage {

    private static final Pattern KEY = Pattern.compile("^tenants/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    private final String bucket;
    private final String baseUrl;
    private final GoogleAccessTokenProvider tokens;
    private final Duration timeout;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    GcsDocumentStorage(String bucket, String baseUrl, GoogleAccessTokenProvider tokens, Duration timeout) {
        if (bucket == null || !bucket.matches("^[a-z0-9][a-z0-9._-]{1,220}[a-z0-9]$")) {
            throw new IllegalArgumentException("sp3.documents.gcs-bucket is not a valid bucket name");
        }
        this.bucket = bucket;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.tokens = tokens;
        this.timeout = timeout;
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public StoredObject put(UUID tenantId, InputStream content, long maxBytes) throws IOException {
        String key = "tenants/" + tenantId + "/" + UUID.randomUUID();
        Path temp = Files.createTempFile("sp3-upload-", ".part");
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
            URI uri = URI.create(baseUrl + "/upload/storage/v1/b/" + bucket + "/o?uploadType=media&ifGenerationMatch=0&name=" + encode(key));
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .header("Authorization", "Bearer " + token())
                    .header("Content-Type", "application/octet-stream")
                    .timeout(timeout)
                    .POST(HttpRequest.BodyPublishers.ofFile(temp))
                    .build();
            HttpResponse<Void> response = send(request, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() / 100 != 2) {
                throw new IOException("Cloud Storage refused the upload (HTTP " + response.statusCode() + ").");
            }
            return new StoredObject(key, size, HexFormat.of().formatHex(digest.digest()));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Override
    public InputStream open(String objectKey) throws IOException {
        checkKey(objectKey);
        HttpRequest request = HttpRequest.newBuilder(URI.create(objectUrl(objectKey) + "?alt=media"))
                .header("Authorization", "Bearer " + token())
                .timeout(timeout)
                .GET()
                .build();
        HttpResponse<InputStream> response = send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            response.body().close();
            throw new IOException("Cloud Storage could not return the object (HTTP " + response.statusCode() + ").");
        }
        return response.body();
    }

    @Override
    public void delete(String objectKey) throws IOException {
        checkKey(objectKey);
        HttpRequest request = HttpRequest.newBuilder(URI.create(objectUrl(objectKey)))
                .header("Authorization", "Bearer " + token())
                .timeout(timeout)
                .DELETE()
                .build();
        HttpResponse<Void> response = send(request, HttpResponse.BodyHandlers.discarding());
        int status = response.statusCode();
        if (status / 100 != 2 && status != 404) {
            throw new IOException("Cloud Storage could not delete the object (HTTP " + status + ").");
        }
    }

    private String objectUrl(String key) {
        return baseUrl + "/storage/v1/b/" + bucket + "/o/" + encode(key);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static void checkKey(String objectKey) throws IOException {
        if (objectKey == null || !KEY.matcher(objectKey).matches()) {
            throw new IOException("Invalid object key");
        }
    }

    private String token() throws IOException {
        try {
            return tokens.token();
        } catch (GcpException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) throws IOException {
        try {
            return client.send(request, handler);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while talking to Cloud Storage.", e);
        }
    }
}
