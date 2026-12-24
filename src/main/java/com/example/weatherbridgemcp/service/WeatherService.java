package com.example.weatherbridgemcp.service;

import com.example.weatherbridgemcp.exception.WeatherServiceException;
import com.example.weatherbridgemcp.model.ForecastData;
import com.example.weatherbridgemcp.model.WeatherData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Provides MCP tools for retrieving weather data from the OpenWeatherMap API.
 *
 * <p>Methods annotated with {@link Tool} are automatically discovered by the
 * {@code MethodToolCallbackProvider} registered in the application context and
 * exposed to AI agents via the MCP SSE endpoint.
 */
@Slf4j
@Service
public class WeatherService {

    /** Longest city query accepted. Real place names are far shorter than this. */
    static final int MAX_CITY_LENGTH = 100;

    static final int MIN_FORECAST_DAYS = 1;
    static final int MAX_FORECAST_DAYS = 5;

    private final RestTemplate restTemplate;
    private final String apiKey;
    private final String baseUrl;

    public WeatherService(
            RestTemplate restTemplate,
            @Value("${openweathermap.api-key}") String apiKey,
            @Value("${openweathermap.base-url}") String baseUrl) {
        this.restTemplate = restTemplate;
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
    }

    /**
     * MCP tool: returns the current weather for the given city.
     *
     * @param city city name, e.g. "London" or "New York"
     * @return formatted weather summary
     */
    @Tool(description = """
            Get the current weather conditions for a city.
            Returns temperature (°C), feels-like temperature, weather description,
            humidity, wind speed, pressure, and visibility.
            Example cities: "London", "New York", "Tokyo", "Sydney".
            """)
    public String getCurrentWeather(String city) {
        String cityName = validateCity(city);
        log.info("Fetching current weather for: {}", cityName);

        URI uri = upstreamUri("/weather")
                .encode()
                .buildAndExpand(Map.of("city", cityName, "appid", apiKey))
                .toUri();

        WeatherData data = callUpstream(cityName, () -> restTemplate.getForObject(uri, WeatherData.class));
        if (data == null || data.getMain() == null) {
            throw new WeatherServiceException("No data returned for city: " + cityName);
        }
        return formatCurrentWeather(data);
    }

    /**
     * MCP tool: returns a multi-day weather forecast for the given city.
     *
     * @param city city name, e.g. "Paris"
     * @param days number of days to forecast (1–5)
     * @return formatted daily forecast summary
     */
    @Tool(description = """
            Get a multi-day weather forecast for a city.
            Provide the city name and the number of days (1 to 5).
            Returns a daily summary with temperature, min/max, and conditions.
            Example cities: "Paris", "Berlin", "São Paulo".
            """)
    public String getForecast(String city, int days) {
        String cityName = validateCity(city);
        validateDays(days);
        log.info("Fetching {}-day forecast for: {}", days, cityName);

        URI uri = upstreamUri("/forecast")
                .queryParam("cnt", days * 8) // OpenWeatherMap provides 3-hour slots; 8 per day
                .encode()
                .buildAndExpand(Map.of("city", cityName, "appid", apiKey))
                .toUri();

        ForecastData data = callUpstream(cityName, () -> restTemplate.getForObject(uri, ForecastData.class));
        if (data == null || data.getList() == null || data.getList().isEmpty()) {
            throw new WeatherServiceException("No forecast data returned for city: " + cityName);
        }
        return formatForecast(data, days);
    }

    // -------------------------------------------------------------------------
    // Input validation
    // -------------------------------------------------------------------------

    /**
     * Checks the city argument and returns it trimmed.
     * The value is never echoed back when it fails, because it may hold control characters.
     */
    static String validateCity(String city) {
        if (city == null || city.isBlank()) {
            throw WeatherServiceException.clientError("City must not be blank.");
        }
        String trimmed = city.strip();
        if (trimmed.length() > MAX_CITY_LENGTH) {
            throw WeatherServiceException.clientError(
                    "City must be at most " + MAX_CITY_LENGTH + " characters, received " + trimmed.length() + ".");
        }
        if (trimmed.chars().anyMatch(Character::isISOControl)) {
            throw WeatherServiceException.clientError("City must not contain control characters.");
        }
        return trimmed;
    }

    static void validateDays(int days) {
        if (days < MIN_FORECAST_DAYS || days > MAX_FORECAST_DAYS) {
            throw WeatherServiceException.clientError("Forecast days must be between "
                    + MIN_FORECAST_DAYS + " and " + MAX_FORECAST_DAYS + ", received: " + days);
        }
    }

    // -------------------------------------------------------------------------
    // Upstream request helpers
    // -------------------------------------------------------------------------

    /**
     * Starts the upstream URI. The city and the API key are URI template variables,
     * so {@code encode()} percent-encodes them and a city such as {@code "a&b=c"}
     * cannot add or change query parameters.
     */
    private UriComponentsBuilder upstreamUri(String path) {
        return UriComponentsBuilder
                .fromUriString(baseUrl + path)
                .queryParam("q", "{city}")
                .queryParam("appid", "{appid}")
                .queryParam("units", "metric");
    }

    /**
     * Runs an upstream call and maps every failure to a {@link WeatherServiceException}.
     * Messages and log lines never include the request URL, because the URL carries the API key.
     */
    private <T> T callUpstream(String cityName, Supplier<T> call) {
        try {
            return call.get();
        } catch (HttpClientErrorException.NotFound e) {
            throw WeatherServiceException.clientError(
                    "City not found: \"" + cityName + "\". Check the spelling or try a larger nearby city.");
        } catch (HttpClientErrorException.Unauthorized e) {
            throw new WeatherServiceException(
                    "Invalid API key. Please update openweathermap.api-key in application.properties.");
        } catch (HttpClientErrorException e) {
            throw new WeatherServiceException("Weather API error (" + e.getStatusCode() + "): " + e.getMessage());
        } catch (HttpServerErrorException e) {
            log.warn("Upstream weather API returned {}", e.getStatusCode().value());
            throw new WeatherServiceException("Weather API is unavailable (upstream returned "
                    + e.getStatusCode().value() + "). Try again later.", e);
        } catch (ResourceAccessException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            log.warn("Upstream weather API could not be reached: {}", cause.getClass().getSimpleName());
            throw new WeatherServiceException(
                    "Weather API could not be reached (network error or timeout). Try again later.", e);
        } catch (RestClientException e) {
            log.warn("Upstream weather API response could not be read: {}", e.getClass().getSimpleName());
            throw new WeatherServiceException("Weather API returned a response that could not be read.", e);
        }
    }

    // -------------------------------------------------------------------------
    // Formatting helpers
    // -------------------------------------------------------------------------

    private String formatCurrentWeather(WeatherData data) {
        WeatherData.MainData main = data.getMain();
        WeatherData.Wind wind = data.getWind();
        String condition = (data.getWeather() != null && !data.getWeather().isEmpty())
                ? capitalise(data.getWeather().get(0).getDescription())
                : "Unknown";
        String country = (data.getSys() != null) ? ", " + data.getSys().getCountry() : "";

        return String.format("""
                Current weather in %s%s:
                  Conditions:   %s
                  Temperature:  %.1f°C (feels like %.1f°C)
                  Min / Max:    %.1f°C / %.1f°C
                  Humidity:     %d%%
                  Wind:         %.1f m/s
                  Pressure:     %d hPa
                  Visibility:   %,d m
                """,
                data.getName(), country,
                condition,
                main.getTemp(), main.getFeelsLike(),
                main.getTempMin(), main.getTempMax(),
                main.getHumidity(),
                wind != null ? wind.getSpeed() : 0.0,
                main.getPressure(),
                data.getVisibility() != null ? data.getVisibility() : 0
        );
    }

    private String formatForecast(ForecastData data, int days) {
        String cityName = (data.getCity() != null) ? data.getCity().getName() : "Unknown";
        String country  = (data.getCity() != null && data.getCity().getCountry() != null)
                ? ", " + data.getCity().getCountry() : "";

        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%d-day forecast for %s%s:%n%n", days, cityName, country));

        // Take the mid-morning slot for each day (index 3 = +9 h from midnight = 09:00)
        // OpenWeatherMap slots: 0→00:00, 1→03:00, 2→06:00, 3→09:00, 4→12:00 …
        int slotsPerDay = 8;
        for (int day = 0; day < days; day++) {
            int slotIndex = day * slotsPerDay + Math.min(3, data.getList().size() - 1 - day * slotsPerDay);
            if (slotIndex >= data.getList().size()) break;

            ForecastData.ForecastItem item = data.getList().get(slotIndex);
            String desc = (item.getWeather() != null && !item.getWeather().isEmpty())
                    ? capitalise(item.getWeather().get(0).getDescription())
                    : "Unknown";
            String date = (item.getDtTxt() != null && item.getDtTxt().length() >= 10)
                    ? item.getDtTxt().substring(0, 10) : "N/A";

            sb.append(String.format("  %s:  %.1f°C (min %.1f°C / max %.1f°C)  —  %s%n",
                    date,
                    item.getMain().getTemp(),
                    item.getMain().getTempMin(),
                    item.getMain().getTempMax(),
                    desc));
        }
        return sb.toString();
    }

    private String capitalise(String text) {
        if (text == null || text.isEmpty()) return text;
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}
