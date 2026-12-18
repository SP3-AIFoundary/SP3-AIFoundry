package com.sp3.foundry.platform.aimodel;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Request and response bodies of the model management APIs. Responses never contain a secret value; the secret
 * reference is the NAME of a secret (for example a Secret Manager resource), which is shown only to platform operators.
 */
public final class ModelDtos {

    private ModelDtos() {}

    public record ProviderResponse(
            UUID providerId, String code, String name, String status,
            int connectTimeoutMs, int readTimeoutMs, int maxRetries, int breakerFailureRatePercent, int breakerOpenSeconds,
            boolean approved, UUID approvedBy, Instant approvedAt, String approvalNote,
            boolean secretConfigured, String secretReference,
            Instant createdAt, Instant updatedAt, long version) {}

    public record CreateProviderRequest(
            String code, String name, Integer connectTimeoutMs, Integer readTimeoutMs, Integer maxRetries,
            Integer breakerFailureRatePercent, Integer breakerOpenSeconds) {}

    /** Fields left out (null) are unchanged. The code and the status cannot be changed here. */
    public record UpdateProviderRequest(
            String name, Integer connectTimeoutMs, Integer readTimeoutMs, Integer maxRetries,
            Integer breakerFailureRatePercent, Integer breakerOpenSeconds) {}

    public record ApprovalRequest(String note) {}

    public record StatusRequest(String status) {}

    public record SecretReferenceRequest(String secretReference) {}

    public record ModelResponse(
            UUID modelId, UUID providerId, String providerCode, String modelCode, String displayName, String status,
            boolean supportsChat, boolean supportsEmbedding, boolean supportsStreaming, boolean supportsStructuredOutput,
            Integer contextWindowTokens, Integer maxOutputTokens, Integer embeddingDimensions,
            BigDecimal inputPricePerMillion, BigDecimal outputPricePerMillion, String priceCurrency, LocalDate priceAsOf,
            String notes, Instant createdAt, Instant updatedAt, long version) {}

    /** The provider, model code, chat flag, embedding flag and embedding size are fixed once created. */
    public record CreateModelRequest(
            UUID providerId, String modelCode, String displayName, Boolean supportsChat, Boolean supportsEmbedding,
            Boolean supportsStreaming, Boolean supportsStructuredOutput, Integer contextWindowTokens,
            Integer maxOutputTokens, Integer embeddingDimensions, String notes) {}

    /** Fields left out (null) are unchanged. */
    public record UpdateModelRequest(
            String displayName, Boolean supportsStreaming, Boolean supportsStructuredOutput,
            Integer contextWindowTokens, Integer maxOutputTokens, String notes) {}

    /** Replaces all price information; every field null clears it. Prices are estimates entered by an administrator. */
    public record PriceRequest(BigDecimal inputPricePerMillion, BigDecimal outputPricePerMillion, String currency, LocalDate asOf) {}

    public record TenantAccessResponse(
            UUID configId, UUID modelId, String providerCode, String modelCode, String displayName, String purpose,
            boolean enabled, Instant updatedAt, long version) {}

    public record SetTenantAccessRequest(UUID modelId, String purpose, Boolean enabled) {}

    /** What a tenant user may know about a model enabled for their own tenant: no prices, no secret reference. */
    public record TenantModelResponse(
            UUID modelId, String provider, String displayName, String purpose, boolean supportsStreaming,
            boolean supportsStructuredOutput, Integer contextWindowTokens, Integer maxOutputTokens, Integer embeddingDimensions) {}

    /** Outcome of a test call. The reply text is deliberately not included. */
    public record ConnectionTestResponse(
            boolean ok, String errorCode, long latencyMs, Long inputTokens, Long outputTokens, String providerCode, String modelCode) {}
}
