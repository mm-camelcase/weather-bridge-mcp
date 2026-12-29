package com.example.weatherbridgemcp.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Translates application exceptions into RFC 7807 Problem Detail responses
 * for the optional REST controller endpoints.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    private final String apiKey;

    public GlobalExceptionHandler(@Value("${openweathermap.api-key}") String apiKey) {
        this.apiKey = apiKey;
    }

    @ExceptionHandler(WeatherServiceException.class)
    public ProblemDetail handleWeatherServiceException(WeatherServiceException ex) {
        if (ex.isClientError()) {
            log.warn("Client error: {}", LogText.quote(ex.getMessage(), apiKey));
            ProblemDetail detail = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
            detail.setTitle("Invalid Request");
            detail.setDetail(ex.getMessage());
            return detail;
        }
        log.warn("Weather service error: {}", LogText.quote(ex.getMessage(), apiKey));
        ProblemDetail detail = ProblemDetail.forStatus(HttpStatus.BAD_GATEWAY);
        detail.setTitle("Weather Service Error");
        detail.setDetail(ex.getMessage());
        return detail;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleIllegalArgument(IllegalArgumentException ex) {
        log.warn("Invalid request: {}", LogText.quote(ex.getMessage(), apiKey));
        ProblemDetail detail = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
        detail.setTitle("Invalid Request");
        detail.setDetail(ex.getMessage());
        return detail;
    }
}
