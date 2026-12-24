package com.example.weatherbridgemcp.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitFilterTest {

    private static MockHttpServletResponse send(RateLimitFilter filter, String uri, String remoteAddr) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setRemoteAddr(remoteAddr);
        // A caller cannot dodge the limit by claiming another address.
        request.addHeader("X-Forwarded-For", "203.0.113." + System.nanoTime() % 250);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void requestsOverTheLimitGet429WithRetryAfter() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(2);

        assertThat(send(filter, "/sse", "10.0.0.1").getStatus()).isEqualTo(200);
        assertThat(send(filter, "/mcp/message", "10.0.0.1").getStatus()).isEqualTo(200);

        MockHttpServletResponse limited = send(filter, "/weather/current/London", "10.0.0.1");
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(Integer.parseInt(limited.getHeader("Retry-After"))).isBetween(1, 60);
        assertThat(limited.getContentAsString()).contains("rate_limited");

        // Another address has its own budget.
        assertThat(send(filter, "/sse", "10.0.0.2").getStatus()).isEqualTo(200);
    }

    @Test
    void healthCheckIsNotLimited() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(1);
        assertThat(send(filter, "/sse", "10.0.0.1").getStatus()).isEqualTo(200);
        assertThat(send(filter, "/sse", "10.0.0.1").getStatus()).isEqualTo(429);

        for (int i = 0; i < 20; i++) {
            assertThat(send(filter, "/weather/health", "10.0.0.1").getStatus()).isEqualTo(200);
        }
    }

    @Test
    void limitOfZeroTurnsTheFilterOff() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(0);

        for (int i = 0; i < 200; i++) {
            assertThat(send(filter, "/sse", "10.0.0.1").getStatus()).isEqualTo(200);
        }
    }
}
