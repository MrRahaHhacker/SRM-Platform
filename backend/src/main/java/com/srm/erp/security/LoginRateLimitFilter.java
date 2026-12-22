package com.srm.erp.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sliding-window per-client rate limiter for auth endpoints.
 * In multi-node production deployments, back this with Redis (Bucket4j / Spring Data Redis).
 */
@Component
public class LoginRateLimitFilter extends OncePerRequestFilter {

    private final SecurityProperties props;
    private final Map<String, Deque<Long>> requestWindows = new ConcurrentHashMap<>();

    public LoginRateLimitFilter(SecurityProperties props) {
        this.props = props;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String path = request.getRequestURI();
        if ("POST".equalsIgnoreCase(request.getMethod())
                && ("/api/v1/auth/login".equals(path) || "/api/v1/auth/bootstrap-admin".equals(path))) {
            String key = resolveClientIp(request) + ":" + path;
            if (!tryAcquire(key, props.loginRateLimitPerMinute(), 60_000L)) {
                response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.getWriter().write(
                        "{\"timestamp\":\"" + Instant.now() + "\",\"status\":429,"
                                + "\"error\":\"Too Many Requests\","
                                + "\"message\":\"Too many authentication attempts. Please wait a minute and retry.\","
                                + "\"path\":\"" + path + "\",\"fieldErrors\":{}}"
                );
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    private boolean tryAcquire(String key, int maxRequests, long windowMs) {
        long now = System.currentTimeMillis();
        long cutoff = now - windowMs;
        Deque<Long> deque = requestWindows.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (deque) {
            while (!deque.isEmpty() && deque.peekFirst() < cutoff) {
                deque.pollFirst();
            }
            if (deque.size() >= maxRequests) {
                return false;
            }
            deque.addLast(now);
            return true;
        }
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
