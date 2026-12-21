package com.sp3.foundry.platform.aimodel.gateway;

import java.util.List;

/**
 * Texts to embed. {@code inputType} matters for asymmetric retrieval models: documents are embedded as PASSAGE and a
 * user's question as QUERY. The texts are document content: they are never logged.
 */
public record EmbeddingRequest(List<String> inputs, InputType inputType) {

    public enum InputType { PASSAGE, QUERY }

    public EmbeddingRequest {
        if (inputs == null || inputs.isEmpty() || inputs.stream().anyMatch(t -> t == null || t.isBlank())) {
            throw new IllegalArgumentException("At least one non-blank text is required");
        }
        inputs = List.copyOf(inputs);
        inputType = inputType == null ? InputType.PASSAGE : inputType;
    }
}
