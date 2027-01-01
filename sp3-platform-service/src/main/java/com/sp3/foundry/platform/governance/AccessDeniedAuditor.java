package com.sp3.foundry.platform.governance;

import com.sp3.foundry.platform.identity.jwt.AccessTokenService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * Records DENIED for refused attempts at sensitive endpoints only (decision E-06): the platform APIs, the audit trail and the governance
 * APIs. Ordinary 403s on everyday endpoints are not recorded, or the log would fill with noise. At most 20 entries per person per minute
 * (so a loop cannot flood the log). Only the method, the path and ids are recorded, never the body or the query string. A failure here
 * never changes the 403 the caller gets.
 */
@Component
public class AccessDeniedAuditor {

    private static final Logger log = LoggerFactory.getLogger(AccessDeniedAuditor.class);
    static final int MAX_PER_MINUTE = 20;
    private static final long WINDOW_MILLIS = 60_000;
    private static final int MAX_TRACKED = 10_000;

    private final AuditRecorder audit;
    private final Clock clock;
    private final Map<String, Deque<Long>> recent = new ConcurrentHashMap<>();

    AccessDeniedAuditor(AuditRecorder audit, Clock clock) {
        this.audit = audit;
        this.clock = clock;
    }

    static boolean sensitive(String path, String method) {
        return path != null && (path.startsWith("/api/v1/platform/") || path.startsWith("/api/v1/audit-logs")
                || path.startsWith("/api/v1/governance/") || (path.startsWith("/api/v1/documents/") && "DELETE".equals(method)));
    }

    public void record(HttpServletRequest request) {
        try {
            String path = request.getRequestURI();
            if (!sensitive(path, request.getMethod())) {
                return;
            }
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            UUID actor = null;
            UUID tenant = null;
            if (auth != null && auth.isAuthenticated() && auth.getName() != null) {
                try {
                    actor = UUID.fromString(auth.getName());
                } catch (IllegalArgumentException ignored) {
                    // not a person we can name
                }
                if (auth.getPrincipal() instanceof Jwt jwt && jwt.getClaimAsString(AccessTokenService.CLAIM_TENANT) != null) {
                    try {
                        tenant = UUID.fromString(jwt.getClaimAsString(AccessTokenService.CLAIM_TENANT));
                    } catch (IllegalArgumentException ignored) {
                        // no tenant to show
                    }
                }
            }
            if (actor == null || !allow(actor.toString())) {
                return;
            }
            String resource = request.getMethod() + " " + path;
            audit.recordIndependently(new AuditEvent(tenant, actor, AuditActions.ACCESS_DENIED, "ENDPOINT",
                    resource.length() > 100 ? resource.substring(0, 100) : resource, AuditOutcome.DENIED, Map.of("method", request.getMethod())));
        } catch (RuntimeException e) {
            log.warn("A refused access could not be recorded: {}", e.getClass().getSimpleName());
        }
    }

    private boolean allow(String key) {
        long now = clock.millis();
        if (recent.size() > MAX_TRACKED) {
            recent.clear();
        }
        Deque<Long> times = recent.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && now - times.peekFirst() > WINDOW_MILLIS) {
                times.pollFirst();
            }
            if (times.size() >= MAX_PER_MINUTE) {
                return false;
            }
            times.addLast(now);
            return true;
        }
    }
}
