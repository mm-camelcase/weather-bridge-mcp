package com.example.weatherbridgemcp.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Refuses requests whose {@code Origin} header is not allowed, to stop DNS rebinding from a
 * web page. A request without the header passes. Allowed: {@code http} or {@code https} on
 * {@code localhost}, {@code 127.0.0.1} or {@code [::1]} on any port, and each origin in
 * {@code weatherbridge.security.allowed-origins}. The answer for any other origin is 403.
 *
 * <p>Runs before {@link RateLimitFilter} and {@link BearerTokenAuthFilter}. The health check is open.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class OriginCheckFilter extends OncePerRequestFilter {

    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    private record Origin(String scheme, String host, int port) {
    }

    private final Set<Origin> allowed;

    public OriginCheckFilter(@Value("${weatherbridge.security.allowed-origins:}") String allowedOrigins) {
        Set<Origin> parsed = new HashSet<>();
        if (allowedOrigins != null) {
            for (String entry : allowedOrigins.split(",")) {
                Origin origin = parse(entry.strip());
                if (origin != null) {
                    parsed.add(origin);
                }
            }
        }
        this.allowed = Collections.unmodifiableSet(parsed);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return OpenPaths.isHealthCheck(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var values = request.getHeaders(HttpHeaders.ORIGIN);
        boolean ok = true;
        while (values != null && values.hasMoreElements()) {
            ok &= isAllowed(values.nextElement());
        }
        if (ok) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"forbidden\",\"message\":\"Origin not allowed.\"}");
    }

    private boolean isAllowed(String header) {
        Origin origin = parse(header == null ? "" : header.strip());
        if (origin == null) {
            return false;
        }
        return LOCAL_HOSTS.contains(origin.host()) || allowed.contains(origin);
    }

    /** Reads {@code scheme://host[:port]}. Returns {@code null} for anything else. */
    private static Origin parse(String value) {
        if (value.isEmpty()) {
            return null;
        }
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            return null;
        }
        String scheme = uri.getScheme() == null ? null : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return null;
        }
        String host = uri.getHost();
        if (host == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || (uri.getRawPath() != null && !uri.getRawPath().isEmpty())) {
            return null;
        }
        int port = uri.getPort() != -1 ? uri.getPort() : ("https".equals(scheme) ? 443 : 80);
        return new Origin(scheme, host.toLowerCase(Locale.ROOT), port);
    }
}
