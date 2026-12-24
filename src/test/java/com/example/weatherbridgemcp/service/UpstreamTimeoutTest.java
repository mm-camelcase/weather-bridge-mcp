package com.example.weatherbridgemcp.service;

import com.example.weatherbridgemcp.WeatherBridgeMcpApplication;
import com.example.weatherbridgemcp.audit.ToolAuditLog;
import com.example.weatherbridgemcp.exception.WeatherServiceException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.web.client.RestTemplate;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Checks the read timeout against a real socket. The {@link RestTemplate} is built
 * by the same bean method the application uses, pointed at a local server that
 * does not answer in time.
 */
class UpstreamTimeoutTest {

    private static final String API_KEY = "test-api-key";

    private HttpServer slowUpstream;
    private final CountDownLatch release = new CountDownLatch(1);

    @BeforeEach
    void startSlowUpstream() throws Exception {
        slowUpstream = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        slowUpstream.createContext("/", exchange -> {
            try {
                // Hold the response until the test is over, far longer than the read timeout.
                release.await(30, TimeUnit.SECONDS);
                byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        slowUpstream.start();
    }

    @AfterEach
    void stopSlowUpstream() {
        release.countDown();
        slowUpstream.stop(0);
    }

    @Test
    void slowUpstream_failsWithUpstreamErrorOnceTheReadTimeoutPasses() {
        RestTemplate restTemplate = new WeatherBridgeMcpApplication()
                .restTemplate(new RestTemplateBuilder(), Duration.ofSeconds(2), Duration.ofMillis(300));
        String baseUrl = "http://127.0.0.1:" + slowUpstream.getAddress().getPort();
        WeatherService weatherService = new WeatherService(restTemplate, API_KEY, baseUrl, new ToolAuditLog(API_KEY));

        long start = System.nanoTime();
        assertThatThrownBy(() -> weatherService.getCurrentWeather("London"))
                .isInstanceOfSatisfying(WeatherServiceException.class, e -> {
                    assertThat(e.isClientError()).isFalse();
                    assertThat(e.getMessage()).contains("could not be reached").doesNotContain(API_KEY);
                });
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        // Without a read timeout the call would wait for the 30 second hold above.
        assertThat(elapsed).isLessThan(Duration.ofSeconds(10));
    }
}
