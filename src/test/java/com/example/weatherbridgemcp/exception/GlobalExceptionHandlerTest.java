package com.example.weatherbridgemcp.exception;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.ProblemDetail;

@ExtendWith(OutputCaptureExtension.class)
class GlobalExceptionHandlerTest {

    private static final String API_KEY = "handler-test-key-9d4e";

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler(API_KEY);

    @Test
    void clientErrorMapsToBadRequest() {
        ProblemDetail detail =
                handler.handleWeatherServiceException(WeatherServiceException.clientError("City not found"));

        assertThat(detail.getStatus()).isEqualTo(400);
        assertThat(detail.getTitle()).isEqualTo("Invalid Request");
        assertThat(detail.getDetail()).isEqualTo("City not found");
    }

    @Test
    void upstreamErrorMapsToBadGateway() {
        ProblemDetail detail = handler.handleWeatherServiceException(new WeatherServiceException("Upstream failed"));

        assertThat(detail.getStatus()).isEqualTo(502);
        assertThat(detail.getTitle()).isEqualTo("Weather Service Error");
        assertThat(detail.getDetail()).isEqualTo("Upstream failed");
    }

    @Test
    void illegalArgumentMapsToBadRequest() {
        ProblemDetail detail = handler.handleIllegalArgument(new IllegalArgumentException("Bad input"));

        assertThat(detail.getStatus()).isEqualTo(400);
        assertThat(detail.getTitle()).isEqualTo("Invalid Request");
        assertThat(detail.getDetail()).isEqualTo("Bad input");
    }

    @Test
    void everyLogLineGetsTheSameCleanUpAsAnAuditLine(CapturedOutput output) {
        String message = "a\u2028b\u2029c\r\nforged appid=" + API_KEY + " end";

        handler.handleWeatherServiceException(WeatherServiceException.clientError(message));
        handler.handleWeatherServiceException(new WeatherServiceException(message));
        handler.handleIllegalArgument(new IllegalArgumentException(message));

        String cleaned = "\"a b c  forged appid=*** end\"";
        assertThat(output.getAll())
                .contains("Client error: " + cleaned)
                .contains("Weather service error: " + cleaned)
                .contains("Invalid request: " + cleaned)
                .doesNotContain("\u2028", "\u2029", "c\r\nforged", API_KEY);
    }
}
