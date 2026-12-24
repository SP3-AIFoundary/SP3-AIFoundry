package com.sp3.foundry.platform.retrieval;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of retrieval (EPIC-07). All optional.
 *
 * @param defaultLimit      chunks returned when the caller gives no limit (default 8)
 * @param maxLimit          the most chunks one call may ask for (default 20)
 * @param maxQueryChars     longest question accepted (default 2000)
 * @param maxKnowledgeBases most knowledge bases one call may search (default 10)
 * @param minSimilarity     cosine similarity (0..1) below which the best hit does not count as evidence. Off by default (decision
 *                          G-09): a sensible value cannot be chosen without real embeddings and example questions, so until it
 *                          is measured only "no readable chunk was found" reports insufficient evidence.
 */
@ConfigurationProperties(prefix = "sp3.retrieval")
public record RetrievalProperties(Integer defaultLimit, Integer maxLimit, Integer maxQueryChars, Integer maxKnowledgeBases,
                                  Double minSimilarity) {

    public RetrievalProperties {
        defaultLimit = defaultLimit == null ? 8 : defaultLimit;
        maxLimit = maxLimit == null ? 20 : maxLimit;
        maxQueryChars = maxQueryChars == null ? 2000 : maxQueryChars;
        maxKnowledgeBases = maxKnowledgeBases == null ? 10 : maxKnowledgeBases;
        if (maxLimit < 1 || maxLimit > 100) {
            throw new IllegalArgumentException("sp3.retrieval.max-limit must be between 1 and 100");
        }
        if (defaultLimit < 1 || defaultLimit > maxLimit) {
            throw new IllegalArgumentException("sp3.retrieval.default-limit must be between 1 and max-limit");
        }
        if (maxQueryChars < 10 || maxQueryChars > 20_000) {
            throw new IllegalArgumentException("sp3.retrieval.max-query-chars must be between 10 and 20000");
        }
        if (maxKnowledgeBases < 1 || maxKnowledgeBases > 100) {
            throw new IllegalArgumentException("sp3.retrieval.max-knowledge-bases must be between 1 and 100");
        }
        if (minSimilarity != null && (minSimilarity < 0.0 || minSimilarity > 1.0)) {
            throw new IllegalArgumentException("sp3.retrieval.min-similarity must be between 0 and 1");
        }
    }
}
