package com.example.weatherbridgemcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Starts the application the way it runs out of the box: no {@code MCP_AUTH_TOKEN}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "openweathermap.api-key=test-key",
        "openweathermap.base-url=https://api.openweathermap.org/data/2.5",
        "weatherbridge.security.auth-token="
})
@ExtendWith(OutputCaptureExtension.class)
class WeatherBridgeMcpApplicationTests {

    @LocalServerPort
    private int port;

    @Test
    void contextLoads() {
        // Verifies the Spring context starts up without errors
    }

    @Test
    void withoutATokenTheServerWarnsAtStartupAndAcceptsRequestsWithoutAuthorization(CapturedOutput output)
            throws Exception {
        assertThat(output.getAll())
                .containsPattern("WARN .*MCP_AUTH_TOKEN is not set: the server is running WITHOUT authentication");
        assertThat(output.getAll()).contains("Rate limit is ON: 60 requests per minute per remote address.");

        // days=9 fails validation before any call to OpenWeatherMap: 400, not 401.
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/weather/forecast/London?days=9"))
                        .timeout(Duration.ofSeconds(10)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(400);
    }
}
