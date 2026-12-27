package com.example.weatherbridgemcp.exception;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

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
}
