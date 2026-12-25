package com.example.weatherbridgemcp.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Optional bearer-token check for the MCP endpoints ({@code /sse}, {@code /mcp/message})
 * and the REST test endpoints.
 *
 * <p>When the {@code MCP_AUTH_TOKEN} environment variable is set, every request except the
 * health check must carry {@code Authorization: Bearer <token>} or it gets a 401. When it
 * is not set, the filter lets everything through and the application logs a warning at
 * start-up.
 *
 * <p>This is one shared token, not per-user authentication. See the Security section of
 * the README for what it does and does not cover.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class BearerTokenAuthFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    /** SHA-256 of the configured token, or {@code null} when no token is configured. */
    private final byte[] expectedDigest;

    public BearerTokenAuthFilter(@Value("${weatherbridge.security.auth-token:}") String token) {
        this.expectedDigest = (token == null || token.isBlank()) ? null : sha256(token.strip());
    }

    public boolean isEnabled() {
        return expectedDigest != null;
    }

    /** Says at start-up which mode the server runs in. The token itself is never logged. */
    @EventListener(ApplicationReadyEvent.class)
    public void reportMode() {
        if (isEnabled()) {
            log.info("Bearer-token authentication is ON for the MCP endpoints and the REST test endpoints.");
        } else {
            log.warn("MCP_AUTH_TOKEN is not set: the server is running WITHOUT authentication. "
                    + "Anyone who can reach this port can call the tools and spend the OpenWeatherMap API key. "
                    + "Set MCP_AUTH_TOKEN before exposing it beyond localhost.");
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !isEnabled() || OpenPaths.isHealthCheck(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (hasValidToken(request.getHeader(HttpHeaders.AUTHORIZATION))) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"unauthorized\",\"message\":\"Missing or invalid bearer token.\"}");
    }

    private boolean hasValidToken(String authorization) {
        if (authorization == null
                || !authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return false;
        }
        String presented = authorization.substring(BEARER_PREFIX.length()).strip();
        // Both sides are hashed first, so the comparison always runs over 32 bytes and its
        // timing does not depend on the token's length or on where the first difference is.
        return MessageDigest.isEqual(sha256(presented), expectedDigest);
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", e);
        }
    }
}
