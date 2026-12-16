package com.sp3.foundry.platform.aimodel.gateway;

/** A resolved secret. It never prints its value, so an accidental log line or exception message cannot leak it. */
public final class Credential {

    private final String value;

    public Credential(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("credential must not be blank");
        }
        this.value = value;
    }

    /** For the adapter that puts it on the outgoing provider request, and nothing else. */
    public String reveal() { return value; }

    @Override
    public String toString() { return "Credential[redacted]"; }
}
