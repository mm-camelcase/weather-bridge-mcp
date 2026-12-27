package com.example.weatherbridgemcp.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class OriginCheckFilterTest {

    private static MockHttpServletResponse send(OriginCheckFilter filter, String uri, String origin) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        if (origin != null) {
            request.addHeader("Origin", origin);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        if (response.getStatus() == 403) {
            assertThat(chain.getRequest()).as("request must go no further").isNull();
        }
        return response;
    }

    private static int status(OriginCheckFilter filter, String origin) throws Exception {
        return send(filter, "/sse", origin).getStatus();
    }

    @Test
    void requestWithoutOriginPasses() throws Exception {
        assertThat(status(new OriginCheckFilter(""), null)).isEqualTo(200);
    }

    @Test
    void localOriginsPassOnAnyPort() throws Exception {
        OriginCheckFilter filter = new OriginCheckFilter("");
        for (String origin : new String[] {"http://localhost", "http://localhost:3000", "https://localhost:8443",
                "http://127.0.0.1:5173", "http://[::1]:3000", "HTTP://LOCALHOST:3000"}) {
            assertThat(status(filter, origin)).as(origin).isEqualTo(200);
        }
    }

    @Test
    void otherOriginsAreRefusedWithoutEchoingTheValue() throws Exception {
        OriginCheckFilter filter = new OriginCheckFilter("");
        for (String origin : new String[] {"http://evil.example", "null", "not an origin", "localhost",
                "http://localhost.example.com", "http://localhost.example.com:3000", "ftp://localhost",
                "http://localhost@evil.example", "http://evil.example/localhost", ""}) {
            MockHttpServletResponse response = send(filter, "/sse", origin);
            assertThat(response.getStatus()).as(origin).isEqualTo(403);
            assertThat(response.getContentType()).startsWith("application/json");
            assertThat(response.getContentAsString()).contains("forbidden");
            if (!origin.isEmpty()) {
                assertThat(response.getContentAsString()).doesNotContain(origin);
            }
        }
    }

    @Test
    void originsFromTheSettingPassIgnoringCase() throws Exception {
        OriginCheckFilter filter = new OriginCheckFilter(" https://App.Example.com , http://other.example:8080 ");

        assertThat(status(filter, "https://app.example.com")).isEqualTo(200);
        assertThat(status(filter, "HTTPS://APP.EXAMPLE.COM")).isEqualTo(200);
        assertThat(status(filter, "http://other.example:8080")).isEqualTo(200);
        assertThat(status(filter, "http://app.example.com")).isEqualTo(403);
        assertThat(status(filter, "https://app.example.com:8443")).isEqualTo(403);
        assertThat(status(filter, "http://other.example")).isEqualTo(403);
    }

    @Test
    void healthCheckIsNotChecked() throws Exception {
        assertThat(send(new OriginCheckFilter(""), "/weather/health", "http://evil.example").getStatus())
                .isEqualTo(200);
    }
}
