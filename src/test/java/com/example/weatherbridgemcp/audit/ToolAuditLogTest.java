package com.example.weatherbridgemcp.audit;

import com.example.weatherbridgemcp.exception.WeatherServiceException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class ToolAuditLogTest {

    private static final String API_KEY = "audit-test-key-52c1";

    private final ToolAuditLog auditLog = new ToolAuditLog(API_KEY);

    @Test
    void successfulCall_logsToolArgumentsOutcomeAndDuration(CapturedOutput output) {
        String result = auditLog.start("getForecast").arg("city", "Berlin").arg("days", 3).ok("the forecast");

        assertThat(result).isEqualTo("the forecast");
        assertThat(output.getAll())
                .containsPattern("INFO .*tool_call tool=getForecast args=\\{city=\"Berlin\", days=3} outcome=ok duration_ms=\\d+");
    }

    @Test
    void clientError_logsOutcomeAndReason(CapturedOutput output) {
        WeatherServiceException error = WeatherServiceException.clientError("City must not be blank.");

        assertThat(auditLog.start("getCurrentWeather").failed(error)).isSameAs(error);

        assertThat(output.getAll()).containsPattern(
                "tool_call tool=getCurrentWeather args=\\{} outcome=client_error duration_ms=\\d+ reason=\"City must not be blank.\"");
    }

    @Test
    void upstreamErrorAndUnexpectedError_haveTheirOwnOutcomes(CapturedOutput output) {
        auditLog.start("getCurrentWeather").arg("city", "London")
                .failed(new WeatherServiceException("Weather API is unavailable"));
        auditLog.start("getCurrentWeather").arg("city", "Paris")
                .failed(new IllegalStateException("boom"));

        assertThat(output.getAll()).contains("args={city=\"London\"} outcome=upstream_error");
        assertThat(output.getAll()).contains("args={city=\"Paris\"} outcome=error");
    }

    @Test
    void apiKeyIsRemovedFromEveryField(CapturedOutput output) {
        auditLog.start("getCurrentWeather")
                .arg("city", "x" + API_KEY)
                .failed(new WeatherServiceException("Weather API error (400): bad request for appid " + API_KEY));

        assertThat(output.getAll()).contains("tool_call tool=getCurrentWeather");
        assertThat(output.getAll()).contains("city=\"x***\"").contains("for appid ***\"");
        assertThat(output.getAll()).doesNotContain(API_KEY);
    }

    @Test
    void valuesAreKeptOnOneLineQuotedAndBounded(CapturedOutput output) {
        auditLog.start("getCurrentWeather")
                .failed(new IllegalStateException("line one\nline two \"quoted\" " + "z".repeat(300)));

        String line = output.getAll().lines().filter(l -> l.contains("tool_call")).findFirst().orElseThrow();
        assertThat(line).contains("reason=\"line one line two \\\"quoted\\\" zzz");
        assertThat(line).endsWith("...\"");
        assertThat(line.length()).isLessThan(500);
    }
}
