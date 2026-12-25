package com.example.weatherbridgemcp.service;

import com.example.weatherbridgemcp.audit.ToolAuditLog;
import com.example.weatherbridgemcp.exception.WeatherServiceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestToUriTemplate;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class WeatherServiceTest {

    private static final String BASE_URL = "https://api.openweathermap.org/data/2.5";
    private static final String API_KEY  = "test-api-key";

    private WeatherService weatherService;
    private MockRestServiceServer mockServer;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        mockServer = MockRestServiceServer.createServer(restTemplate);
        weatherService = new WeatherService(restTemplate, API_KEY, BASE_URL, new ToolAuditLog(API_KEY));
    }

    // ── getCurrentWeather ──────────────────────────────────────────────────────

    @Test
    void getCurrentWeather_returnsFormattedSummary() {
        mockServer.expect(requestToUriTemplate(
                        BASE_URL + "/weather?q={city}&appid={key}&units=metric", "London", API_KEY))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(londonWeatherJson(), MediaType.APPLICATION_JSON));

        String result = weatherService.getCurrentWeather("London");

        assertThat(result).contains("London", "UK");
        assertThat(result).contains("15.0°C");
        assertThat(result).contains("Overcast clouds");
        assertThat(result).contains("80%");   // humidity
    }

    @Test
    void getCurrentWeather_cityNotFound_throwsWeatherServiceException() {
        mockServer.expect(requestToUriTemplate(
                        BASE_URL + "/weather?q={city}&appid={key}&units=metric", "Atlantis", API_KEY))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> weatherService.getCurrentWeather("Atlantis"))
                .isInstanceOf(WeatherServiceException.class)
                .hasMessageContaining("City not found");
    }

    @Test
    void getCurrentWeather_unauthorised_throwsWeatherServiceException() {
        mockServer.expect(requestToUriTemplate(
                        BASE_URL + "/weather?q={city}&appid={key}&units=metric", "London", API_KEY))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> weatherService.getCurrentWeather("London"))
                .isInstanceOf(WeatherServiceException.class)
                .hasMessageContaining("Invalid API key");
    }

    // ── Upstream failures ──────────────────────────────────────────────────────

    @Test
    void upstreamServerError_isMappedToUpstreamError() {
        mockServer.expect(requestTo(BASE_URL + "/weather?q=London&appid=" + API_KEY + "&units=metric"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> weatherService.getCurrentWeather("London"))
                .isInstanceOfSatisfying(WeatherServiceException.class, e -> {
                    assertThat(e.isClientError()).isFalse();
                    assertThat(e.getMessage()).contains("503").doesNotContain(API_KEY);
                });
    }

    @Test
    void otherUpstreamClientError_isReportedWithoutTheApiKeyOrTheQueryString() {
        mockServer.expect(requestTo(BASE_URL + "/weather?q=London&appid=" + API_KEY + "&units=metric"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"cod\":429,\"message\":\"Too many requests\"}"));

        assertThatThrownBy(() -> weatherService.getCurrentWeather("London"))
                .isInstanceOfSatisfying(WeatherServiceException.class, e -> {
                    assertThat(e.isClientError()).isFalse();
                    assertThat(e.getMessage()).contains("429").doesNotContain(API_KEY).doesNotContain("appid");
                });
    }

    @Test
    void upstreamServerError_onForecast_isMappedToUpstreamError() {
        mockServer.expect(requestTo(BASE_URL + "/forecast?q=Paris&appid=" + API_KEY + "&units=metric&cnt=16"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> weatherService.getForecast("Paris", 2))
                .isInstanceOfSatisfying(WeatherServiceException.class, e -> {
                    assertThat(e.isClientError()).isFalse();
                    assertThat(e.getMessage()).contains("500").doesNotContain(API_KEY);
                });
    }

    @Test
    void upstreamIoError_isMappedToUpstreamError() {
        mockServer.expect(requestTo(BASE_URL + "/weather?q=London&appid=" + API_KEY + "&units=metric"))
                .andRespond(withException(new IOException("Connection reset")));

        assertThatThrownBy(() -> weatherService.getCurrentWeather("London"))
                .isInstanceOfSatisfying(WeatherServiceException.class, e -> {
                    assertThat(e.isClientError()).isFalse();
                    assertThat(e.getMessage()).contains("could not be reached").doesNotContain(API_KEY);
                });
    }

    @Test
    void cancelledUpstreamCall_isMappedToUpstreamError() {
        // On a read timeout the JDK HTTP client can cancel the exchange and let a bare
        // CancellationException through, without Spring's ResourceAccessException around it.
        mockServer.expect(requestTo(BASE_URL + "/weather?q=London&appid=" + API_KEY + "&units=metric"))
                .andRespond(request -> {
                    throw new CancellationException("request timed out");
                });

        assertThatThrownBy(() -> weatherService.getCurrentWeather("London"))
                .isInstanceOfSatisfying(WeatherServiceException.class, e -> {
                    assertThat(e.isClientError()).isFalse();
                    assertThat(e.getMessage()).contains("could not be reached").doesNotContain(API_KEY);
                });
    }

    @Test
    void unreadableUpstreamBody_isMappedToUpstreamError() {
        mockServer.expect(requestTo(BASE_URL + "/weather?q=London&appid=" + API_KEY + "&units=metric"))
                .andRespond(withSuccess("<html>not json</html>", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> weatherService.getCurrentWeather("London"))
                .isInstanceOfSatisfying(WeatherServiceException.class, e -> {
                    assertThat(e.isClientError()).isFalse();
                    assertThat(e.getMessage()).contains("could not be read").doesNotContain(API_KEY);
                });
    }

    // ── Upstream URL encoding ──────────────────────────────────────────────────

    @Test
    void getCurrentWeather_encodesSpaceAndAmpersandInCity() {
        mockServer.expect(requestTo(
                        BASE_URL + "/weather?q=Newcastle%20%26%20Gateshead&appid=" + API_KEY + "&units=metric"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(londonWeatherJson(), MediaType.APPLICATION_JSON));

        weatherService.getCurrentWeather("Newcastle & Gateshead");

        mockServer.verify();
    }

    @Test
    void getCurrentWeather_cityCannotAddUpstreamQueryParameters() {
        mockServer.expect(requestTo(
                        BASE_URL + "/weather?q=London%26units%3Dimperial%26appid%3Dother&appid=" + API_KEY + "&units=metric"))
                .andRespond(withSuccess(londonWeatherJson(), MediaType.APPLICATION_JSON));

        weatherService.getCurrentWeather("London&units=imperial&appid=other");

        mockServer.verify();
    }

    @Test
    void getCurrentWeather_bracesInCityAreNotTreatedAsUriVariables() {
        mockServer.expect(requestTo(
                        BASE_URL + "/weather?q=%7Bappid%7D&appid=" + API_KEY + "&units=metric"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> weatherService.getCurrentWeather("{appid}"))
                .isInstanceOf(WeatherServiceException.class)
                .hasMessageContaining("City not found");

        mockServer.verify();
    }

    @Test
    void getForecast_encodesSpaceAndAmpersandInCity() {
        mockServer.expect(requestTo(
                        BASE_URL + "/forecast?q=Newcastle%20%26%20Gateshead&appid=" + API_KEY + "&units=metric&cnt=8"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(parisForecastJson(), MediaType.APPLICATION_JSON));

        weatherService.getForecast("Newcastle & Gateshead", 1);

        mockServer.verify();
    }

    // ── Input validation ───────────────────────────────────────────────────────

    @Test
    void city_isTrimmedBeforeTheUpstreamCall() {
        mockServer.expect(requestTo(BASE_URL + "/weather?q=London&appid=" + API_KEY + "&units=metric"))
                .andRespond(withSuccess(londonWeatherJson(), MediaType.APPLICATION_JSON));

        weatherService.getCurrentWeather("  London  ");

        mockServer.verify();
    }

    @Test
    void blankCity_isRejectedAsClientErrorWithoutAnUpstreamCall() {
        for (String city : new String[] {null, "", "   ", "\t"}) {
            assertThatThrownBy(() -> weatherService.getCurrentWeather(city))
                    .isInstanceOfSatisfying(WeatherServiceException.class,
                            e -> assertThat(e.isClientError()).isTrue())
                    .hasMessageContaining("must not be blank");
            assertThatThrownBy(() -> weatherService.getForecast(city, 3))
                    .isInstanceOfSatisfying(WeatherServiceException.class,
                            e -> assertThat(e.isClientError()).isTrue())
                    .hasMessageContaining("must not be blank");
        }
        mockServer.verify(); // no request was made
    }

    @Test
    void tooLongCity_isRejectedAsClientError() {
        String city = "a".repeat(WeatherService.MAX_CITY_LENGTH + 1);

        assertThatThrownBy(() -> weatherService.getCurrentWeather(city))
                .isInstanceOfSatisfying(WeatherServiceException.class,
                        e -> assertThat(e.isClientError()).isTrue())
                .hasMessageContaining("at most 100 characters");
        mockServer.verify();
    }

    @Test
    void cityAtMaxLength_isAccepted() {
        String city = "a".repeat(WeatherService.MAX_CITY_LENGTH);
        mockServer.expect(requestTo(BASE_URL + "/weather?q=" + city + "&appid=" + API_KEY + "&units=metric"))
                .andRespond(withSuccess(londonWeatherJson(), MediaType.APPLICATION_JSON));

        weatherService.getCurrentWeather(city);

        mockServer.verify();
    }

    @Test
    void cityWithControlCharacters_isRejectedAndNotEchoed() {
        for (String city : new String[] {"Lon\ndon", "London\r\nX-Injected: 1", "Paris\u0000", "Ber\u007Flin"}) {
            assertThatThrownBy(() -> weatherService.getForecast(city, 2))
                    .isInstanceOfSatisfying(WeatherServiceException.class, e -> {
                        assertThat(e.isClientError()).isTrue();
                        assertThat(e.getMessage()).doesNotContain("Injected");
                    })
                    .hasMessageContaining("control characters");
        }
        mockServer.verify();
    }

    // ── getForecast ────────────────────────────────────────────────────────────

    @Test
    void getForecast_returnsFormattedForecast() {
        mockServer.expect(requestToUriTemplate(
                        BASE_URL + "/forecast?q={city}&appid={key}&units=metric&cnt={cnt}", "Paris", API_KEY, "8"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(parisForecastJson(), MediaType.APPLICATION_JSON));

        String result = weatherService.getForecast("Paris", 1);

        assertThat(result).contains("Paris", "FR");
        assertThat(result).contains("1-day forecast");
        // The fixture has no city timezone, so dates fall back to UTC.
        assertThat(result).contains("(dates in UTC)");
        assertThat(result).contains("2023-03-28:  min 15.0°C / max 20.0°C, Clear sky (partial day: 1 of 8 slots, from 11:00)");
    }

    @Test
    void getForecast_reportsMinAndMaxAcrossAllSlotsOfEachDay() {
        // Two full days from midnight UTC. The old code reported one slot per day (09:00).
        double[] temps = {
                10.0, 9.0, 8.0, 12.0, 17.0, 21.0, 19.0, 14.0,   // 2023-06-10
                11.0, 10.0, 9.5, 13.0, 18.0, 22.5, 20.0, 15.0    // 2023-06-11
        };
        String[] conditions = {
                "clear sky", "clear sky", "clear sky", "few clouds", "few clouds", "clear sky", "clear sky", "clear sky",
                "light rain", "light rain", "light rain", "light rain", "overcast clouds", "overcast clouds", "light rain", "clear sky"
        };
        expectForecast("Berlin", 2, forecastJson("Berlin", "DE", 0, Instant.parse("2023-06-10T00:00:00Z"), temps, conditions));

        String result = weatherService.getForecast("Berlin", 2);

        assertThat(result).contains("2-day forecast for Berlin, DE (dates in the city's local time, UTC+00:00):");
        assertThat(result).contains("2023-06-10:  min 8.0°C / max 21.0°C, Clear sky\n");
        assertThat(result).contains("2023-06-11:  min 9.5°C / max 22.5°C, Light rain\n");
        assertThat(result).doesNotContain("partial day");
        assertThat(forecastLines(result)).hasSize(2);
    }

    @Test
    void getForecast_usesSlotLevelMinAndMaxWhenTheyAreWider() {
        // OpenWeatherMap can report temp_min below temp and temp_max above it for a slot.
        String json = """
                {
                  "list": [
                    {"dt": 1686355200, "main": {"temp": 10.0, "temp_min": 7.4, "temp_max": 10.0}, "weather": [{"description": "mist"}]},
                    {"dt": 1686366000, "main": {"temp": 15.0, "temp_min": 15.0, "temp_max": 16.8}, "weather": [{"description": "mist"}]}
                  ],
                  "city": {"name": "Oslo", "country": "NO", "timezone": 0}
                }
                """;
        expectForecast("Oslo", 1, json);

        String result = weatherService.getForecast("Oslo", 1);

        assertThat(result).contains("2023-06-10:  min 7.4°C / max 16.8°C, Mist");
    }

    @Test
    void getForecast_missingTemperaturesAreNotReportedAsZero() {
        // Slot 1 has no temp_min, slot 2 has no temp_max, slot 3 has no temp and is skipped.
        expectForecast("Oslo", 1, """
                {
                  "list": [
                    {"dt": 1686355200, "main": {"temp": 10.0, "temp_max": 11.0}, "weather": [{"description": "mist"}]},
                    {"dt": 1686366000, "main": {"temp": 12.0, "temp_min": 9.0}, "weather": [{"description": "mist"}]},
                    {"dt": 1686376800, "main": {"humidity": 60}, "weather": [{"description": "mist"}]}
                  ],
                  "city": {"name": "Oslo", "country": "NO", "timezone": 0}
                }
                """);

        String result = weatherService.getForecast("Oslo", 1);

        assertThat(result).contains("2023-06-10:  min 9.0°C / max 12.0°C, Mist (partial day: 2 of 8 slots");
    }

    @Test
    void getForecast_noTemperaturesAtAll_isAnUpstreamError() {
        expectForecast("Oslo", 1, """
                {"list": [{"dt": 1686355200, "main": {"humidity": 60}}], "city": {"name": "Oslo", "timezone": 0}}
                """);

        assertThatThrownBy(() -> weatherService.getForecast("Oslo", 1))
                .isInstanceOfSatisfying(WeatherServiceException.class,
                        e -> assertThat(e.isClientError()).isFalse())
                .hasMessageContaining("No usable forecast slots");
    }

    @Test
    void getForecast_groupsSlotsByDateInTheCitysLocalTime() {
        // Tokyo is UTC+9. The first slot is 09:00 UTC, which is 18:00 local on 2023-06-10.
        // The third slot is 15:00 UTC on the 10th, which is 00:00 local on the 11th: it must
        // count towards the 11th, not the 10th.
        double[] temps = {
                20.0, 19.0,                                       // 2023-06-10 local: 18:00, 21:00
                30.0, 17.0, 16.0, 21.0, 25.0, 27.0, 24.0, 21.0,   // 2023-06-11 local: 00:00 to 21:00
                18.0, 17.0, 16.5, 20.0, 23.0, 5.0                 // 2023-06-12 local: beyond the 2 days asked for
        };
        String[] conditions = new String[temps.length];
        Arrays.fill(conditions, "scattered clouds");
        expectForecast("Tokyo", 2, forecastJson("Tokyo", "JP", 32400, Instant.parse("2023-06-10T09:00:00Z"), temps, conditions));

        String result = weatherService.getForecast("Tokyo", 2);

        assertThat(result).contains("(dates in the city's local time, UTC+09:00)");
        assertThat(result).contains(
                "2023-06-10:  min 19.0°C / max 20.0°C, Scattered clouds (partial day: 2 of 8 slots, from 18:00)");
        assertThat(result).contains("2023-06-11:  min 16.0°C / max 30.0°C, Scattered clouds\n");
        assertThat(result).doesNotContain("2023-06-12");
        assertThat(forecastLines(result)).hasSize(2);
    }

    @Test
    void getForecast_handlesANegativeUtcOffset() {
        // New York in winter is UTC-5. 03:00 UTC on the 10th is 22:00 local on the 9th.
        double[] temps = {1.0, -2.0, -4.0, -3.0, 0.0, 3.0, 4.0, 2.0};
        String[] conditions = {"snow", "snow", "snow", "snow", "snow", "clear sky", "clear sky", "clear sky"};
        expectForecast("New York", 1, forecastJson("New York", "US", -18000, Instant.parse("2023-01-10T03:00:00Z"), temps, conditions));

        String result = weatherService.getForecast("New York", 1);

        assertThat(result).contains("(dates in the city's local time, UTC-05:00)");
        assertThat(result).contains("2023-01-09:  min 1.0°C / max 1.0°C, Snow (partial day: 1 of 8 slots, from 22:00)");
        assertThat(result).doesNotContain("2023-01-10");
        assertThat(forecastLines(result)).hasSize(1);
    }

    @Test
    void getForecast_emptySlotList_isAnUpstreamError() {
        expectForecast("Paris", 1, """
                {"list": [], "city": {"name": "Paris", "country": "FR"}}
                """);

        assertThatThrownBy(() -> weatherService.getForecast("Paris", 1))
                .isInstanceOfSatisfying(WeatherServiceException.class,
                        e -> assertThat(e.isClientError()).isFalse())
                .hasMessageContaining("No forecast data");
    }

    @Test
    void getForecast_invalidDays_throwsWeatherServiceException() {
        for (int days : new int[] {0, 6, -1, Integer.MAX_VALUE}) {
            assertThatThrownBy(() -> weatherService.getForecast("London", days))
                    .isInstanceOfSatisfying(WeatherServiceException.class,
                            e -> assertThat(e.isClientError()).isTrue())
                    .hasMessageContaining("between 1 and 5");
        }
        mockServer.verify(); // no request was made
    }

    // ── Test fixtures ──────────────────────────────────────────────────────────

    private void expectForecast(String city, int days, String json) {
        mockServer.expect(requestToUriTemplate(
                        BASE_URL + "/forecast?q={city}&appid={key}&units=metric&cnt={cnt}", city, API_KEY, days * 8))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    /** The per-date lines of a forecast result (they start with two spaces and a year). */
    private List<String> forecastLines(String result) {
        return result.lines().filter(line -> line.matches("^  \\d{4}-\\d{2}-\\d{2}:.*")).toList();
    }

    /**
     * Builds an OpenWeatherMap forecast payload with one 3-hour slot per temperature,
     * starting at {@code firstSlot}. Each slot reports temp_min and temp_max equal to temp.
     */
    private String forecastJson(String city, String country, int timezoneSeconds, Instant firstSlot,
                                double[] temps, String[] conditions) {
        DateTimeFormatter dtTxt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);
        List<String> slots = new ArrayList<>();
        for (int i = 0; i < temps.length; i++) {
            Instant slot = firstSlot.plusSeconds(i * 3L * 3600);
            slots.add(String.format(Locale.ROOT, """
                    {
                      "dt": %d,
                      "main": {"temp": %.1f, "feels_like": %.1f, "temp_min": %.1f, "temp_max": %.1f, "humidity": 60},
                      "weather": [{"main": "X", "description": "%s"}],
                      "wind": {"speed": 3.0},
                      "dt_txt": "%s"
                    }""", slot.getEpochSecond(), temps[i], temps[i], temps[i], temps[i], conditions[i], dtTxt.format(slot)));
        }
        return String.format(Locale.ROOT, """
                {
                  "cnt": %d,
                  "list": [%s],
                  "city": {"name": "%s", "country": "%s", "timezone": %d}
                }
                """, temps.length, String.join(",", slots), city, country, timezoneSeconds);
    }

    private String londonWeatherJson() {
        return """
                {
                  "name": "London",
                  "weather": [{"id": 804, "main": "Clouds", "description": "overcast clouds", "icon": "04d"}],
                  "main": {"temp": 15.0, "feels_like": 13.5, "temp_min": 12.0, "temp_max": 17.0, "humidity": 80, "pressure": 1012},
                  "wind": {"speed": 5.1, "deg": 270},
                  "clouds": {"all": 90},
                  "sys": {"country": "UK", "sunrise": 1680000000, "sunset": 1680045000},
                  "visibility": 9000
                }
                """;
    }

    private String parisForecastJson() {
        return """
                {
                  "list": [
                    {
                      "dt": 1680001200,
                      "main": {"temp": 18.0, "feels_like": 17.0, "temp_min": 15.0, "temp_max": 20.0, "humidity": 65},
                      "weather": [{"main": "Clear", "description": "clear sky"}],
                      "wind": {"speed": 3.2},
                      "dt_txt": "2023-03-28 09:00:00"
                    }
                  ],
                  "city": {"name": "Paris", "country": "FR"}
                }
                """;
    }
}
