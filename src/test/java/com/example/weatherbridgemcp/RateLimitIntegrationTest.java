package com.example.weatherbridgemcp;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the application with a limit of 3 requests a minute and checks the HTTP layer:
 * 429 above the limit, for requests with and without the token, and an open health check.
 *
 * <p>The requests used here fail validation or authentication before any call to
 * OpenWeatherMap, so no upstream is needed.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "openweathermap.api-key=test-key",
        "openweathermap.base-url=http://127.0.0.1:9/unused",
        "weatherbridge.security.auth-token=" + RateLimitIntegrationTest.AUTH_TOKEN,
        "weatherbridge.security.rate-limit-per-minute=3"
})
class RateLimitIntegrationTest {

    static final String AUTH_TOKEN = "rate-limit-test-token-c03f58";

    private static final String INVALID_FORECAST = "/weather/forecast/London?days=9";

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Test
    void requestsOverTheLimitGet429_withOrWithoutTheToken_andHealthStaysOpen() throws Exception {
        // Three requests are allowed. A request with a wrong token counts as well.
        assertThat(get(INVALID_FORECAST, AUTH_TOKEN).statusCode()).isEqualTo(400);
        assertThat(get(INVALID_FORECAST, AUTH_TOKEN).statusCode()).isEqualTo(400);
        assertThat(get(INVALID_FORECAST, "wrong-token").statusCode()).isEqualTo(401);

        HttpResponse<String> limited = get(INVALID_FORECAST, AUTH_TOKEN);
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(Integer.parseInt(limited.headers().firstValue("Retry-After").orElseThrow())).isBetween(1, 60);
        assertThat(limited.body()).contains("rate_limited");

        // The limit is checked before the token, so a caller without the token sees 429 too.
        assertThat(get("/sse", null).statusCode()).isEqualTo(429);
        assertThat(get(INVALID_FORECAST, "wrong-token").statusCode()).isEqualTo(429);

        for (int i = 0; i < 10; i++) {
            assertThat(get("/weather/health", null).statusCode()).isEqualTo(200);
        }
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
