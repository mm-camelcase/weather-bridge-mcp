package com.example.weatherbridgemcp.service;

import com.example.weatherbridgemcp.audit.ToolAuditLog;
import com.example.weatherbridgemcp.exception.WeatherServiceException;
import com.example.weatherbridgemcp.model.ForecastData;
import com.example.weatherbridgemcp.model.WeatherData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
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

    /** OpenWeatherMap returns the forecast in 3-hour slots, so 8 per day. */
    private static final int SLOTS_PER_DAY = 8;

    private static final DateTimeFormatter SLOT_TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final RestTemplate restTemplate;
    private final String apiKey;
    private final String baseUrl;
    private final ToolAuditLog auditLog;

    public WeatherService(
            RestTemplate restTemplate,
            @Value("${openweathermap.api-key}") String apiKey,
            @Value("${openweathermap.base-url}") String baseUrl,
            ToolAuditLog auditLog) {
        this.restTemplate = restTemplate;
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
        this.auditLog = auditLog;
    }

    /**
     * MCP tool: returns the current weather for the given city.
     *
     * @param city city name, e.g. "London" or "New York"
     * @return formatted weather summary
     */
    @Tool(resultConverter = PlainTextToolResultConverter.class, description = """
            Get the current weather conditions for a city.
            Returns temperature (°C), feels-like temperature, weather description,
            humidity, wind speed, pressure, and visibility.
            Example cities: "London", "New York", "Tokyo", "Sydney".
            """)
    public String getCurrentWeather(
            @ToolParam(description = "City name, for example \"London\" or \"New York\". "
                    + "A country code can follow a comma, for example \"Paris,FR\". At most 100 characters.")
            String city) {
        ToolAuditLog.Call audit = auditLog.start("getCurrentWeather");
        try {
            String cityName = validateCity(city);
            audit.arg("city", cityName);
            log.debug("Fetching current weather for: {}", cityName);

            URI uri = upstreamUri("/weather")
                    .encode()
                    .buildAndExpand(Map.of("city", cityName, "appid", apiKey))
                    .toUri();

            WeatherData data = callUpstream(cityName, () -> restTemplate.getForObject(uri, WeatherData.class));
            if (data == null || data.getMain() == null) {
                throw new WeatherServiceException("No data returned for city: " + cityName);
            }
            return audit.ok(formatCurrentWeather(data));
        } catch (RuntimeException e) {
            throw audit.failed(e);
        }
    }

    /**
     * MCP tool: returns a multi-day weather forecast for the given city.
     *
     * @param city city name, e.g. "Paris"
     * @param days number of calendar days to forecast (1 to 5), starting with the first
     *             date that still has forecast slots, normally today in the city's local time
     * @return one line per calendar date with the minimum and maximum temperature
     */
    @Tool(resultConverter = PlainTextToolResultConverter.class, description = """
            Get a multi-day weather forecast for a city.
            Provide the city name and the number of days (1 to 5). Day 1 is the first
            date that still has forecast slots. That is normally today in the city's
            local time, but late in the evening it can be tomorrow.
            Returns one line per calendar date in the city's local time, with the
            minimum and maximum temperature (°C) across the 3-hour forecast slots
            for that date and the most common conditions.
            The first date only covers the slots still to come, so it can be a
            partial day. The line says so when that happens.
            Example cities: "Paris", "Berlin", "São Paulo".
            """)
    public String getForecast(
            @ToolParam(description = "City name, for example \"Paris\" or \"São Paulo\". "
                    + "A country code can follow a comma, for example \"Berlin,DE\". At most 100 characters.")
            String city,
            @ToolParam(description = "Number of calendar days to return, from 1 to 5. "
                    + "Day 1 is the first date that still has forecast slots, normally today in the city's local time.")
            Integer days) {
        ToolAuditLog.Call audit = auditLog.start("getForecast");
        try {
            String cityName = validateCity(city);
            audit.arg("city", cityName);
            validateDays(days);
            audit.arg("days", days);
            log.debug("Fetching {}-day forecast for: {}", days, cityName);

            // The first date with slots (normally today) has 1 to 8 of them and every later date has 8,
            // so days * 8 slots always cover the requested number of calendar dates.
            URI uri = upstreamUri("/forecast")
                    .queryParam("cnt", days * SLOTS_PER_DAY)
                    .encode()
                    .buildAndExpand(Map.of("city", cityName, "appid", apiKey))
                    .toUri();

            ForecastData data = callUpstream(cityName, () -> restTemplate.getForObject(uri, ForecastData.class));
            if (data == null || data.getList() == null || data.getList().isEmpty()) {
                throw new WeatherServiceException("No forecast data returned for city: " + cityName);
            }
            return audit.ok(formatForecast(data, days));
        } catch (RuntimeException e) {
            throw audit.failed(e);
        }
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

    /** {@code days} is boxed so that a missing or null MCP argument gets a clear message, not a NullPointerException. */
    static void validateDays(Integer days) {
        if (days == null) {
            throw WeatherServiceException.clientError("Forecast days is required and must be between "
                    + MIN_FORECAST_DAYS + " and " + MAX_FORECAST_DAYS + ".");
        }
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
        } catch (CancellationException e) {
            // On a read timeout the JDK HTTP client can cancel the exchange and let this through
            // without a ResourceAccessException around it.
            log.warn("Upstream weather API call was cancelled before it finished");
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

    /**
     * Groups the 3-hour slots by calendar date in the city's local time and reports
     * the real minimum and maximum for each date.
     */
    private String formatForecast(ForecastData data, int days) {
        ForecastData.City city = data.getCity();
        String cityName = (city != null && city.getName() != null) ? city.getName() : "Unknown";
        String country  = (city != null && city.getCountry() != null) ? ", " + city.getCountry() : "";
        ZoneOffset offset = cityOffset(city);

        Map<LocalDate, List<Slot>> slotsByDate = new TreeMap<>();
        for (ForecastData.ForecastItem item : data.getList()) {
            if (item == null || item.getMain() == null || item.getMain().getTemp() == null || item.getDt() <= 0) {
                continue;
            }
            OffsetDateTime localTime = Instant.ofEpochSecond(item.getDt()).atOffset(offset);
            slotsByDate.computeIfAbsent(localTime.toLocalDate(), date -> new ArrayList<>())
                    .add(new Slot(localTime, item.getMain(), item.getWeather()));
        }
        if (slotsByDate.isEmpty()) {
            throw new WeatherServiceException("No usable forecast slots returned for city: " + cityName);
        }

        // ZoneOffset prints a zero offset as "Z", which would read as "UTCZ" here.
        String offsetText = offset.getTotalSeconds() == 0 ? "+00:00" : offset.getId();
        String dateBasis = (city != null && city.getTimezone() != null)
                ? "dates in the city's local time, UTC" + offsetText
                : "dates in UTC";

        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "%d-day forecast for %s%s (%s):\n\n", days, cityName, country, dateBasis));

        // Slots after the requested number of dates belong to a partial extra day, so they are dropped.
        slotsByDate.entrySet().stream().limit(days).forEach(entry -> {
            List<Slot> slots = entry.getValue();
            double min = slots.stream()
                    .mapToDouble(slot -> Math.min(slot.main().getTemp(), orTemp(slot, slot.main().getTempMin())))
                    .min().orElseThrow();
            double max = slots.stream()
                    .mapToDouble(slot -> Math.max(slot.main().getTemp(), orTemp(slot, slot.main().getTempMax())))
                    .max().orElseThrow();

            sb.append(String.format(Locale.ROOT, "  %s:  min %.1f°C / max %.1f°C, %s",
                    entry.getKey(), min, max, mostCommonCondition(slots)));
            if (slots.size() < SLOTS_PER_DAY) {
                sb.append(String.format(Locale.ROOT, " (partial day: %d of %d slots, from %s)",
                        slots.size(), SLOTS_PER_DAY, slots.get(0).localTime().format(SLOT_TIME)));
            }
            sb.append('\n');
        });

        sb.append("\nMin and max are taken across the 3-hour forecast slots that fall on each date.\n");
        return sb.toString();
    }

    /** The slot's minimum or maximum, or its {@code temp} when the API response leaves that value out. */
    private static double orTemp(Slot slot, Double value) {
        return value != null ? value : slot.main().getTemp();
    }

    /** The city's UTC offset from the API response, or UTC when it is missing or out of range. */
    private static ZoneOffset cityOffset(ForecastData.City city) {
        if (city == null || city.getTimezone() == null) {
            return ZoneOffset.UTC;
        }
        try {
            return ZoneOffset.ofTotalSeconds(city.getTimezone());
        } catch (DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }

    /** The description seen in most slots. A tie goes to the one that appears first. */
    private String mostCommonCondition(List<Slot> slots) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Slot slot : slots) {
            List<ForecastData.ForecastItem.WeatherCondition> weather = slot.weather();
            if (weather != null && !weather.isEmpty() && weather.get(0).getDescription() != null) {
                counts.merge(weather.get(0).getDescription(), 1, Integer::sum);
            }
        }
        String best = null;
        int bestCount = 0;
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (entry.getValue() > bestCount) {
                best = entry.getKey();
                bestCount = entry.getValue();
            }
        }
        return best != null ? capitalise(best) : "Unknown";
    }

    private String capitalise(String text) {
        if (text == null || text.isEmpty()) return text;
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /** One forecast slot with its start time at the city's UTC offset. */
    private record Slot(
            OffsetDateTime localTime,
            ForecastData.ForecastItem.MainData main,
            List<ForecastData.ForecastItem.WeatherCondition> weather) {
    }
}
