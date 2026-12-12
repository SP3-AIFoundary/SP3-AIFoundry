package com.sp3.foundry.platform.common.web;

import org.slf4j.MDC;

/** Access to the correlation/trace ID of the current request. */
public final class TraceContext {

    public static final String MDC_KEY = "traceId";

    private TraceContext() {}

    public static String current() {
        String id = MDC.get(MDC_KEY);
        return id != null ? id : "unavailable";
    }
}
