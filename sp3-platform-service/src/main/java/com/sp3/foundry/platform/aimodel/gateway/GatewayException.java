package com.sp3.foundry.platform.aimodel.gateway;

/** Failure of a gateway call. The message is a fixed generic text per code and never contains provider output or secrets. */
public class GatewayException extends RuntimeException {

    private final GatewayErrorCode code;

    public GatewayException(GatewayErrorCode code) {
        super(code.name());
        this.code = code;
    }

    public GatewayException(GatewayErrorCode code, Throwable cause) {
        super(code.name(), cause);
        this.code = code;
    }

    public GatewayErrorCode code() { return code; }
}
