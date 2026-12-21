package com.sp3.foundry.platform.aimodel.gateway;

/**
 * One implementation per provider. The adapter owns the HTTP call and MUST honour the timeouts, map every
 * provider error to a {@link GatewayException}, and never put the credential or provider output into a message.
 * Retries and the circuit breaker are done by the gateway, not here.
 */
public interface ProviderAdapter {

    String providerCode();

    ChatResult chat(String modelCode, ChatRequest request, Credential credential, int connectTimeoutMs, int readTimeoutMs);

    /** Providers without embeddings support keep this default: the call is refused with NO_ADAPTER. */
    default EmbeddingResult embed(String modelCode, EmbeddingRequest request, Credential credential, int connectTimeoutMs, int readTimeoutMs) {
        throw new GatewayException(GatewayErrorCode.NO_ADAPTER);
    }
}
