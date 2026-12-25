package com.example.weatherbridgemcp.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Limits how many requests one client can make per minute and answers 429 above that.
 *
 * <p>The client is the remote address of the connection. The bearer token is not used as
 * the key because every caller shares the same token. Forwarding headers such as
 * {@code X-Forwarded-For} are ignored because a caller can set them to anything, so
 * behind a reverse proxy all callers count as one client. That relies on
 * {@code server.forward-headers-strategy=none} in {@code application.properties}.
 *
 * <p>The filter runs before {@link BearerTokenAuthFilter}, so requests with a wrong token
 * count against the limit too. That slows down token guessing.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RateLimitFilter extends OncePerRequestFilter {

    static final int DEFAULT_REQUESTS_PER_MINUTE = 60;

    private final ClientRateLimiter limiter;

    /** @param requestsPerMinute the configured limit, or {@code null} when the setting is empty */
    @Autowired
    public RateLimitFilter(@Value("${weatherbridge.security.rate-limit-per-minute:}") Integer requestsPerMinute) {
        this(new ClientRateLimiter(requestsPerMinute != null ? requestsPerMinute : DEFAULT_REQUESTS_PER_MINUTE));
    }

    RateLimitFilter(ClientRateLimiter limiter) {
        this.limiter = limiter;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void reportMode() {
        if (limiter.isEnabled()) {
            log.info("Rate limit is ON: {} requests per minute per remote address.", limiter.requestsPerMinute());
        } else {
            log.warn("Rate limit is OFF (MCP_RATE_LIMIT_PER_MINUTE is 0 or less).");
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !limiter.isEnabled() || OpenPaths.isHealthCheck(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long retryAfterSeconds = limiter.tryAcquire(request.getRemoteAddr());
        if (retryAfterSeconds == 0) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(429);
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"rate_limited\",\"message\":\"Too many requests. Retry after "
                + retryAfterSeconds + " seconds.\"}");
    }
}
