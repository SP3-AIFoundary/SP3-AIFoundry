package com.sp3.foundry.platform.common.gcp;

/** A Google Cloud call failed. The message never contains a token, a secret value or a response body. */
public class GcpException extends RuntimeException {

    public GcpException(String message) {
        super(message);
    }

    public GcpException(String message, Throwable cause) {
        super(message, cause);
    }
}
