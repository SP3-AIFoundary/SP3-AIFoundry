package com.sp3.foundry.platform.document;

/**
 * A file that cannot be turned into text. The code is the only thing stored and shown (NO_TEXT_EXTRACTED or
 * EXTRACTION_FAILED); the message and cause stay in the server log and never contain file content.
 */
class ExtractionException extends Exception {

    static final String NO_TEXT = "NO_TEXT_EXTRACTED";
    static final String FAILED = "EXTRACTION_FAILED";

    private final String code;

    ExtractionException(String code, String logMessage, Throwable cause) {
        super(logMessage, cause);
        this.code = code;
    }

    String code() {
        return code;
    }
}
