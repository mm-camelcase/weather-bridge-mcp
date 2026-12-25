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
 * Runs the application as if on Kubernetes. Spring Boot then turns on Tomcat's forwarded-header
 * handling unless {@code server.forward-headers-strategy} says otherwise, and the rate limit
 * would count a caller under whatever address it puts in {@code X-Forwarded-For}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "spring.main.cloud-platform=kubernetes",
        "openweathermap.api-key=test-key",
        "openweathermap.base-url=http://127.0.0.1:9/unused",
        "weatherbridge.security.auth-token=",
        "weatherbridge.security.rate-limit-per-minute=2"
})
@ExtendWith(OutputCaptureExtension.class)
class ForwardedHeadersIntegrationTest {

    @LocalServerPort
    private int port;

    @Test
    void onKubernetes_aForwardedAddressDoesNotGetItsOwnBudget(CapturedOutput output) throws Exception {
        // days=9 fails validation, so an allowed request is a 400 and makes no upstream call.
        assertThat(getAs("203.0.113.1")).isEqualTo(400);
        assertThat(getAs("203.0.113.2")).isEqualTo(400);
        assertThat(getAs("203.0.113.3")).isEqualTo(429);

        assertThat(output.getAll().lines().filter(line -> line.contains("tool_call tool=getForecast"))).hasSize(2);
        assertThat(output.getAll()).doesNotContain("203.0.113.");
    }

    private int getAs(String forwardedFor) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/weather/forecast/London?days=9"))
                .header("X-Forwarded-For", forwardedFor)
                .timeout(Duration.ofSeconds(10))
                .GET().build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).statusCode();
    }
}
