package com.example.weatherbridgemcp.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class BearerTokenAuthFilterTest {

    private static final String TOKEN = "unit-test-token-9d41e7";

    private final BearerTokenAuthFilter filter = new BearerTokenAuthFilter(TOKEN);

    /** Runs the filter and says whether the request reached the rest of the chain. */
    private static boolean passes(BearerTokenAuthFilter filter, MockHttpServletRequest request,
                                  MockHttpServletResponse response) throws Exception {
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return chain.getRequest() != null;
    }

    private static MockHttpServletRequest request(String method, String uri, String authorization) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        return request;
    }

    @Test
    void requestWithoutATokenGets401() throws Exception {
        for (String uri : new String[] {"/sse", "/mcp/message", "/weather/current/London", "/weather/forecast/Paris", "/anything"}) {
            MockHttpServletResponse response = new MockHttpServletResponse();

            assertThat(passes(filter, request("GET", uri, null), response)).as(uri).isFalse();
            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
            assertThat(response.getContentAsString()).contains("unauthorized").doesNotContain(TOKEN);
        }
    }

    @Test
    void wrongOrMalformedTokenGets401() throws Exception {
        String[] headers = {
                "Bearer wrong-token",
                "Bearer " + TOKEN + "x",
                "Bearer " + TOKEN.substring(1),
                "Bearer ",
                "Bearer",
                "Basic " + TOKEN,
                TOKEN,
                ""
        };
        for (String header : headers) {
            MockHttpServletResponse response = new MockHttpServletResponse();

            assertThat(passes(filter, request("POST", "/mcp/message", header), response)).as(header).isFalse();
            assertThat(response.getStatus()).isEqualTo(401);
        }
    }

    @Test
    void correctTokenPasses() throws Exception {
        for (String header : new String[] {"Bearer " + TOKEN, "bearer " + TOKEN, "BEARER  " + TOKEN + " "}) {
            MockHttpServletResponse response = new MockHttpServletResponse();

            assertThat(passes(filter, request("GET", "/sse", header), response)).as(header).isTrue();
            assertThat(response.getStatus()).isEqualTo(200);
        }
    }

    @Test
    void healthCheckStaysOpenButLookalikePathsDoNot() throws Exception {
        assertThat(passes(filter, request("GET", "/weather/health", null), new MockHttpServletResponse())).isTrue();
        assertThat(passes(filter, request("HEAD", "/weather/health", null), new MockHttpServletResponse())).isTrue();

        for (String uri : new String[] {
                "/weather/health/", "/weather/health;x=1", "/weather/health/../current/London",
                "/weather/healthy", "/WEATHER/HEALTH", "/weather//health"}) {
            assertThat(passes(filter, request("GET", uri, null), new MockHttpServletResponse())).as(uri).isFalse();
        }
        assertThat(passes(filter, request("POST", "/weather/health", null), new MockHttpServletResponse())).isFalse();
    }

    @Test
    void withoutAConfiguredTokenEverythingPassesAndStartupWarns(CapturedOutput output) throws Exception {
        for (String unset : new String[] {null, "", "   "}) {
            BearerTokenAuthFilter open = new BearerTokenAuthFilter(unset);

            assertThat(open.isEnabled()).isFalse();
            assertThat(passes(open, request("GET", "/sse", null), new MockHttpServletResponse())).isTrue();
            assertThat(passes(open, request("POST", "/mcp/message", "Bearer anything"), new MockHttpServletResponse())).isTrue();
        }

        new BearerTokenAuthFilter("").reportMode();

        assertThat(output.getAll()).containsPattern("WARN .*MCP_AUTH_TOKEN is not set: the server is running WITHOUT authentication");
    }

    @Test
    void startupMessageWithATokenNeverPrintsTheToken(CapturedOutput output) {
        filter.reportMode();

        assertThat(output.getAll()).contains("Bearer-token authentication is ON");
        assertThat(output.getAll()).doesNotContain(TOKEN);
    }
}
