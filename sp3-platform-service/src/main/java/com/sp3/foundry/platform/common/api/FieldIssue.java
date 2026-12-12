package com.sp3.foundry.platform.common.api;

/** One entry of the {@code details} array in the error contract. */
public record FieldIssue(String field, String message) {}
