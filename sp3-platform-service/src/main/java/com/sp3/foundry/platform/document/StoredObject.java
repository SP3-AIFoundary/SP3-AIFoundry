package com.sp3.foundry.platform.document;

/** Result of storing a file: the random key (never shown to browsers), the real size and the SHA-256 in lower-case hex. */
record StoredObject(String objectKey, long sizeBytes, String sha256) {}
