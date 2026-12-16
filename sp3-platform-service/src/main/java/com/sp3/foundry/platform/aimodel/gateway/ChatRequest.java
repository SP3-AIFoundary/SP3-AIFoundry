package com.sp3.foundry.platform.aimodel.gateway;

import java.util.List;

public record ChatRequest(List<ChatMessage> messages, Integer maxOutputTokens, Double temperature) {
    public ChatRequest {
        if (messages == null || messages.isEmpty()) {
            throw new IllegalArgumentException("messages must not be empty");
        }
        messages = List.copyOf(messages);
    }
}
