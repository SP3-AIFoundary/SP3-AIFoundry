package com.sp3.foundry.platform.aimodel.gateway;

/** Normalised failure categories. Provider-specific errors are mapped to one of these by the adapter. */
public enum GatewayErrorCode {
    /** The provider did not answer within the configured timeout. Retryable; counts towards the breaker. */
    TIMEOUT(true, true),
    /** The provider is unreachable or returned a 5xx. Retryable; counts towards the breaker. */
    PROVIDER_UNAVAILABLE(true, true),
    /** The provider throttled the call (429). Retryable; does not open the breaker. */
    RATE_LIMITED(true, false),
    /** The provider rejected the credential. An operator problem, not retried and not counted. */
    AUTH_FAILED(false, false),
    /** The request was rejected as invalid (4xx other than 401/403/429). Not retried. */
    BAD_REQUEST(false, false),
    /** The secret reference could not be resolved. Not retried. */
    SECRET_UNAVAILABLE(false, false),
    /** No adapter is installed for the provider. Not retried. */
    NO_ADAPTER(false, false),
    /** The breaker for the provider is open; the call was not attempted. */
    CIRCUIT_OPEN(false, false),
    /** Anything unexpected inside an adapter. Not retried. */
    PROVIDER_ERROR(false, false);

    private final boolean retryable;
    private final boolean countsForBreaker;

    GatewayErrorCode(boolean retryable, boolean countsForBreaker) {
        this.retryable = retryable;
        this.countsForBreaker = countsForBreaker;
    }

    public boolean retryable() { return retryable; }

    public boolean countsForBreaker() { return countsForBreaker; }
}
