package com.example.weatherbridgemcp;

import com.example.weatherbridgemcp.exception.WeatherServiceException;
import com.example.weatherbridgemcp.service.WeatherService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Runs the application with the {@code dev} profile, which logs at DEBUG, and checks
 * that the OpenWeatherMap API key never reaches the log. The key travels in the
 * {@code appid} query parameter, so any logger that prints a request URL could leak it.
 *
 * <p>Two guards are checked: the RestTemplate loggers are held at INFO in the profile,
 * and the log pattern masks any {@code appid} value.
 *
 * <p>Spring Boot sets Logback up once per JVM. If another test context starts first, the
 * {@code dev} block of {@code logback-spring.xml} is not read again and the root logger
 * stays at INFO. The root level is set here so the levels match a real {@code dev} run
 * whatever order the test classes run in, and they are put back afterwards.
 */
@SpringBootTest
@ActiveProfiles("dev")
@TestPropertySource(properties = {
        "openweathermap.api-key=" + DevProfileLoggingTest.API_KEY,
        "openweathermap.base-url=" + DevProfileLoggingTest.BASE_URL,
        "logging.level.root=DEBUG"
})
@ExtendWith(OutputCaptureExtension.class)
class DevProfileLoggingTest {

    static final String API_KEY = "dev-profile-test-key-7f3a91";
    static final String BASE_URL = "https://api.openweathermap.org/data/2.5";

    private static final String WEATHER_URL = BASE_URL + "/weather?q=London&appid=" + API_KEY + "&units=metric";

    @Autowired
    private RestTemplate restTemplate;

    @Autowired
    private WeatherService weatherService;

    /** Log levels outlive the test context, so reset the ones this class raised. */
    @AfterAll
    static void restoreLogLevels() {
        LoggingSystem logging = LoggingSystem.get(DevProfileLoggingTest.class.getClassLoader());
        logging.setLogLevel(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.INFO);
        logging.setLogLevel("com.example.weatherbridgemcp", null);
        logging.setLogLevel("org.springframework.ai", null);
    }

    @Test
    void devProfileNeverLogsTheApiKey(CapturedOutput output) {
        MockRestServiceServer upstream = MockRestServiceServer.createServer(restTemplate);
        upstream.expect(requestTo(WEATHER_URL)).andRespond(withSuccess("""
                {"name": "London", "main": {"temp": 15.0, "feels_like": 13.5, "temp_min": 12.0, "temp_max": 17.0,
                 "humidity": 80, "pressure": 1012}, "weather": [{"description": "overcast clouds"}]}
                """, MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(WEATHER_URL)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        upstream.expect(requestTo(WEATHER_URL)).andRespond(withException(new IOException("Connection reset")));

        assertThat(weatherService.getCurrentWeather("London")).contains("London");
        assertThatThrownBy(() -> weatherService.getCurrentWeather("London")).isInstanceOf(WeatherServiceException.class);
        assertThatThrownBy(() -> weatherService.getCurrentWeather("London")).isInstanceOf(WeatherServiceException.class);
        upstream.verify();

        // The capture works and the profile really logs at DEBUG.
        assertThat(output.getAll()).contains("Fetching current weather for: London");
        assertThat(output.getAll()).contains("DEBUG");

        assertThat(output.getAll()).doesNotContain(API_KEY);
    }

    @Test
    void anAppidValueIsMaskedWhicheverLoggerPrintsIt(CapturedOutput output) {
        Logger otherLogger = LoggerFactory.getLogger("some.other.http.client");

        otherLogger.debug("HTTP GET {}", WEATHER_URL);
        otherLogger.warn("Request failed", new IllegalStateException("I/O error on GET " + WEATHER_URL));

        assertThat(output.getAll()).contains("HTTP GET " + BASE_URL + "/weather?q=London&appid=***&units=metric");
        assertThat(output.getAll()).contains("IllegalStateException: I/O error on GET " + BASE_URL + "/weather?q=London&appid=***&units=metric");
        assertThat(output.getAll()).doesNotContain(API_KEY);
    }
}
