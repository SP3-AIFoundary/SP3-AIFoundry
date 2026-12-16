package com.sp3.foundry.platform.aimodel.gateway;

/** What to call: the provider settings, the provider's own model identifier and the secret reference (a name only). */
public record GatewayTarget(ProviderSettings settings, String modelCode, String secretReference) {}
