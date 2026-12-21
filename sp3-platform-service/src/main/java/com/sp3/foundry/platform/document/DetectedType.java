package com.sp3.foundry.platform.document;

/** The four supported file types (E-02) with the MIME type stored on the version. */
enum DetectedType {
    PDF("application/pdf"),
    DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    TEXT("text/plain"),
    MARKDOWN("text/markdown");

    private final String mimeType;

    DetectedType(String mimeType) {
        this.mimeType = mimeType;
    }

    String mimeType() {
        return mimeType;
    }

    static DetectedType fromMime(String mime) {
        for (DetectedType t : values()) {
            if (t.mimeType.equals(mime)) {
                return t;
            }
        }
        throw new IllegalArgumentException("Unsupported MIME type");
    }
}
