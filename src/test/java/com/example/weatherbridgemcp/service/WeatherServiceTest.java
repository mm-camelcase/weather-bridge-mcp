package com.example.weatherbridgemcp.service;

import com.example.weatherbridgemcp.exception.WeatherServiceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;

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
        weatherService = new WeatherService(restTemplate, API_KEY, BASE_URL);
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
