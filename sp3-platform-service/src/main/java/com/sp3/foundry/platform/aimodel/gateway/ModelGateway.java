package com.sp3.foundry.platform.aimodel.gateway;

/** The only way platform code calls an AI provider (B-01). */
public interface ModelGateway {

    ChatResult chat(GatewayTarget target, ChatRequest request);

    /** Embeds the texts of the request. Same secret handling, retries and circuit breaker as {@link #chat}. */
    EmbeddingResult embed(GatewayTarget target, EmbeddingRequest request);
}
