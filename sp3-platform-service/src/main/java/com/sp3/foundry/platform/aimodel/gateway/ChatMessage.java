package com.sp3.foundry.platform.aimodel.gateway;

public record ChatMessage(Role role, String content) {
    public enum Role { SYSTEM, USER, ASSISTANT }
}
