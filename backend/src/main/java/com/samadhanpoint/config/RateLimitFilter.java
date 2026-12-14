package com.samadhanpoint.config;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-IP fixed-window rate limiter protecting authentication and AI triage endpoints.
 */
@Component
public class RateLimitFilter implements Filter {
    private static final long WINDOW_MS = 60_000L;
    private static final int AUTH_LIMIT = 30;
    private static final int TRIAGE_LIMIT = 60;
    private static final int GRIEVANCE_SUBMIT_LIMIT = 20;

    private final Map<String, WindowCounter> counters = new ConcurrentHashMap<>();
    private final Clock clock;

    public RateLimitFilter() {
        this(Clock.systemUTC());
    }

    public RateLimitFilter(Clock clock) {
        this.clock = clock;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (request instanceof HttpServletRequest req && response instanceof HttpServletResponse res) {
            String uri = req.getRequestURI();
            int limit = limitFor(req.getMethod(), uri);
            if (limit > 0) {
                String key = clientIp(req) + ":" + bucketFor(uri);
                if (!allow(key, limit)) {
                    res.setStatus(429);
                    res.setHeader("Retry-After", "60");
                    res.setContentType("application/json");
                    res.getWriter().write("{\"success\":false,\"error\":\"Too many requests. Please try again in a minute.\"}");
                    return;
                }
            }
        }
        chain.doFilter(request, response);
    }

    boolean allow(String key, int limit) {
        long now = clock.millis();
        WindowCounter wc = counters.compute(key, (k, existing) -> {
            if (existing == null || now - existing.windowStart >= WINDOW_MS) {
                return new WindowCounter(now);
            }
            return existing;
        });
        if (counters.size() > 10_000) {
            counters.entrySet().removeIf(e -> now - e.getValue().windowStart >= WINDOW_MS);
        }
        return wc.count.incrementAndGet() <= limit;
    }

    private int limitFor(String method, String uri) {
        if (uri == null) return 0;
        if (uri.startsWith("/api/auth/")) return AUTH_LIMIT;
        if (uri.startsWith("/api/triage/")) return TRIAGE_LIMIT;
        if ("POST".equalsIgnoreCase(method) && "/api/grievances".equals(uri)) return GRIEVANCE_SUBMIT_LIMIT;
        return 0;
    }

    private String bucketFor(String uri) {
        if (uri.startsWith("/api/auth/")) return "auth";
        if (uri.startsWith("/api/triage/")) return "triage";
        return "grievance_submit";
    }

    private String clientIp(HttpServletRequest req) {
        String fwd = req.getHeader("X-Forwarded-For");
        if (fwd != null && !fwd.isBlank()) return fwd.split(",")[0].trim();
        return req.getRemoteAddr() == null ? "unknown" : req.getRemoteAddr();
    }

    private static final class WindowCounter {
        final long windowStart;
        final AtomicInteger count = new AtomicInteger(0);
        WindowCounter(long windowStart) { this.windowStart = windowStart; }
    }
}
