package com.sp3.foundry.platform.document;

import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

/**
 * Where the original files live (decision E-01). Keys are random and tenant-scoped ({@code tenants/<tenant id>/<random>});
 * they are stored in the database but never sent to a browser, and they are never derived from a file name. The local-disk
 * adapter is for developer machines only; a cloud adapter is a later task.
 */
interface DocumentStorage {

    /** False when no storage is configured; uploads are then refused and the worker stays idle. */
    boolean available();

    /** Streams the content to a new random key and counts and hashes it on the way. Fails with {@link StorageTooLargeException} above the limit. */
    StoredObject put(UUID tenantId, InputStream content, long maxBytes) throws IOException;

    InputStream open(String objectKey) throws IOException;

    /** Idempotent; a missing object is not an error. */
    void delete(String objectKey) throws IOException;
}
