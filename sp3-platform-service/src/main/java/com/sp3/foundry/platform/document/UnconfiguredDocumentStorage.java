package com.sp3.foundry.platform.document;

import com.sp3.foundry.platform.common.error.ApiException;
import java.io.InputStream;
import java.util.UUID;

/** Used when no storage is configured: reading documents works, uploads are refused with 503 STORAGE_NOT_CONFIGURED. */
final class UnconfiguredDocumentStorage implements DocumentStorage {

    @Override
    public boolean available() {
        return false;
    }

    @Override
    public StoredObject put(UUID tenantId, InputStream content, long maxBytes) {
        throw ApiException.serviceUnavailable("STORAGE_NOT_CONFIGURED", "Document storage is not configured on this server.");
    }

    @Override
    public InputStream open(String objectKey) {
        throw ApiException.serviceUnavailable("STORAGE_NOT_CONFIGURED", "Document storage is not configured on this server.");
    }

    @Override
    public void delete(String objectKey) {
        // nothing is ever stored
    }
}
