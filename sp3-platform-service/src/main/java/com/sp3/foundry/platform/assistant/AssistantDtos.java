package com.sp3.foundry.platform.assistant;

import com.sp3.foundry.platform.retrieval.RetrievalDtos.EvidenceChunk;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request and response bodies of the assistant API (EPIC-08). */
public final class AssistantDtos {

    private AssistantDtos() {}

    /** @param description optional; empty or blank means none */
    public record CreateAssistantRequest(String name, String description) {}

    /**
     * Replaces the name, the description and the whole editable draft (the draft is created from the live version first when
     * there is none). Fields that are left out are cleared, except {@code retrievalLimit} which then returns to its default of 8.
     * A draft may be incomplete; only publishing needs it complete.
     *
     * @param modelId           a chat model from GET /api/v1/models?purpose=CHAT
     * @param temperature       0..1, at most 2 decimals; absent means the provider default
     * @param retrievalLimit    1..20 chunks per question
     * @param minSimilarity     0..1, at most 3 decimals; absent means no minimum
     * @param abstainMessage    what to say when nothing was found, up to 500 characters; absent means the platform default
     * @param knowledgeBaseIds  0..10 active knowledge bases of this tenant
     */
    public record UpdateAssistantRequest(String name, String description, String instructions, UUID modelId, Integer maxOutputTokens,
                                         Double temperature, Integer retrievalLimit, Double minSimilarity, String abstainMessage,
                                         List<UUID> knowledgeBaseIds) {}

    public record KnowledgeBaseRef(UUID knowledgeBaseId, String name, String status) {}

    /** The chat model of a version. {@code available} is false when the model, its provider or its key is no longer usable. */
    public record ModelRef(UUID modelId, String displayName, String providerCode, boolean available) {}

    /** One thing that blocks publishing, or that makes a published assistant need attention. */
    public record Issue(String code, String field, String message) {}

    /**
     * One version of an assistant. {@code instructions} are the text the owner wrote; they are shown only to assistant managers.
     * {@code state} is DRAFT, PUBLISHED or SUPERSEDED.
     */
    public record VersionResponse(UUID versionId, int versionNumber, String state, String instructions, ModelRef model,
                                  Integer maxOutputTokens, Double temperature, int retrievalLimit, Double minSimilarity,
                                  String abstainMessage, List<KnowledgeBaseRef> knowledgeBases, Instant createdAt, Instant updatedAt,
                                  Instant publishedAt) {}

    public record VersionSummary(UUID versionId, int versionNumber, String state, Instant createdAt, Instant publishedAt) {}

    /**
     * @param currentVersionNumber the live version, null until the first publish
     * @param needsAttention       true when the live version can no longer work (see {@code issues} of the detail)
     * @param version              also sent as the ETag and returned as If-Match on every change
     */
    public record AssistantSummary(UUID assistantId, String name, String description, String status, String accessMode,
                                   Integer currentVersionNumber, boolean hasDraft, boolean needsAttention, Instant createdAt,
                                   Instant updatedAt, Instant archivedAt, long version) {}

    /**
     * @param published     the live version, or null
     * @param draft         the editable version, or null (editing creates it)
     * @param draftIssues   what still blocks publishing the draft (empty when it is ready; empty when there is no draft)
     * @param publishedIssues what is wrong with the live version now (empty when it works)
     */
    public record AssistantDetail(AssistantSummary summary, VersionResponse published, VersionResponse draft,
                                  List<Issue> draftIssues, List<Issue> publishedIssues) {}

    /** An assistant that the caller may use. {@code ready} is false while its live version needs attention. */
    public record AvailableAssistant(UUID assistantId, String name, String description, boolean ready) {}

    /** A role or department in an access request. {@code type} is ROLE or DEPARTMENT. */
    public record PrincipalRef(String type, UUID id) {}

    /** @param mode ALL, or RESTRICTED to the listed roles and departments (1..50 entries) */
    public record AccessRequest(String mode, List<PrincipalRef> principals) {}

    public record PrincipalResponse(String type, UUID id, String name) {}

    /** A tenant role that can be listed in an access policy. {@code roleId} is what {@link PrincipalRef} needs. */
    public record RoleOption(UUID roleId, String code, String name, String description) {}

    public record AccessResponse(UUID assistantId, String mode, List<PrincipalResponse> principals, long version) {}

    /** @param source DRAFT or PUBLISHED; absent means the draft when there is one, otherwise the live version */
    public record PlaygroundRequest(String query, String source) {}

    /**
     * What a question would find with the settings of the chosen version (no model answers: EPIC-09). {@code sufficient} is false
     * when nothing readable was found or the best score is below the version's minimum; then a chat would say {@code abstainMessage}
     * (null means the platform default text).
     */
    public record PlaygroundResponse(UUID assistantId, int versionNumber, String state, List<EvidenceChunk> results, Double bestScore,
                                     boolean sufficient, String abstainMessage) {}
}
