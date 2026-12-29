package com.sp3.foundry.platform.subscription;

import java.util.Arrays;
import java.util.Optional;

/**
 * The limits a plan can hold (decision U-01). The name is the key in {@code limits_json}. An absent key means "no limit from the
 * plan" (U-03). The database checks only the shape of the object; this list says which names mean something.
 */
public enum LimitKey {
    MAX_USERS("max_users", "users"),
    MAX_KNOWLEDGE_BASES("max_knowledge_bases", "knowledge bases"),
    MAX_ASSISTANTS("max_assistants", "assistants"),
    MAX_DOCUMENTS("max_documents", "documents"),
    MAX_STORAGE_BYTES("max_storage_bytes", "bytes of stored files"),
    MONTHLY_INPUT_TOKENS("monthly_input_tokens", "input tokens a month"),
    MONTHLY_OUTPUT_TOKENS("monthly_output_tokens", "output tokens a month"),
    MONTHLY_EMBEDDING_TOKENS("monthly_embedding_tokens", "embedding tokens a month"),
    REQUESTS_PER_MINUTE_PER_USER("requests_per_minute_per_user", "requests a minute for each user");

    /** The one non-numeric entry: BLOCK (default) or ALLOW when a token allowance is used up (U-05). */
    public static final String OVERAGE_POLICY = "overage_policy";

    private final String json;
    private final String what;

    LimitKey(String json, String what) {
        this.json = json;
        this.what = what;
    }

    public String json() {
        return json;
    }

    /** Plain words for messages. */
    public String what() {
        return what;
    }

    public static Optional<LimitKey> byJson(String name) {
        return Arrays.stream(values()).filter(k -> k.json.equals(name)).findFirst();
    }
}
