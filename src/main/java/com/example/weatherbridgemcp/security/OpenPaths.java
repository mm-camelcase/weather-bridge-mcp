package com.example.weatherbridgemcp.security;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The paths that stay open: no bearer token and no rate limit.
 *
 * <p>Only the health check is open. The match is exact and on the raw request URI,
 * so a variant such as {@code /weather/health;x=1} or {@code /weather/health/../current/London}
 * is not treated as the health check.
 */
final class OpenPaths {

    static final String HEALTH_PATH = "/weather/health";

    private OpenPaths() {
    }

    static boolean isHealthCheck(HttpServletRequest request) {
        String method = request.getMethod();
        boolean readOnly = "GET".equals(method) || "HEAD".equals(method);
        return readOnly && (request.getContextPath() + HEALTH_PATH).equals(request.getRequestURI());
    }
}
