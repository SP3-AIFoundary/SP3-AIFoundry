package com.sp3.foundry.platform.usage;

/** What a usage record is about. Matches the CHECK in V28. */
public enum UsageKind {
    CHAT,
    EMBEDDING_INDEX,
    EMBEDDING_QUERY,
    /** Reserved: connection tests are made by platform operators and belong to no tenant, so none are recorded yet. */
    TEST;

    public boolean isEmbedding() {
        return this == EMBEDDING_INDEX || this == EMBEDDING_QUERY;
    }
}
