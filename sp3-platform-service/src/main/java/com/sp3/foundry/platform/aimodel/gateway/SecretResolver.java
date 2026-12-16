package com.sp3.foundry.platform.aimodel.gateway;

/** Resolves a secret reference to its value, server-side only (B-02). Throws SECRET_UNAVAILABLE on any failure. */
public interface SecretResolver {

    boolean supports(String reference);

    Credential resolve(String reference);
}
