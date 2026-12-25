package com.example.weatherbridgemcp.audit;

import com.example.weatherbridgemcp.exception.WeatherServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.TimeUnit;

/**
 * Writes one INFO line for each call that reaches a tool method: tool name, validated
 * arguments, outcome and duration.
 *
 * <pre>
 * tool_call tool=getForecast args={city="Berlin", days=3} outcome=ok duration_ms=142
 * tool_call tool=getForecast args={city="Berlin"} outcome=client_error duration_ms=0 reason="Forecast days must be ..."
 * </pre>
 *
 * <p>Calls that fail before the tool method runs leave no line: an unknown tool name, arguments
 * that cannot be converted to the parameter types, and requests answered with 401 or 429.
 *
 * <p>Only arguments that passed validation are recorded in {@code args}. A rejected city is never
 * logged. A rejected number of days appears in the reason. The OpenWeatherMap API key is removed
 * from every argument and reason before the line is written.
 */
@Component
public class ToolAuditLog {

    private static final Logger log = LoggerFactory.getLogger(ToolAuditLog.class);

    private static final int MAX_FIELD_LENGTH = 200;

    private final String apiKey;

    public ToolAuditLog(@Value("${openweathermap.api-key}") String apiKey) {
        this.apiKey = apiKey;
    }

    /** Starts the clock for one tool call. */
    public Call start(String tool) {
        return new Call(tool, System.nanoTime());
    }

    /** One tool call in progress. Finish it with {@link #ok(Object)} or {@link #failed(RuntimeException)}. */
    public final class Call {

        private final String tool;
        private final long startNanos;
        private final Map<String, Object> args = new LinkedHashMap<>();

        private Call(String tool, long startNanos) {
            this.tool = tool;
            this.startNanos = startNanos;
        }

        /** Records an argument. Call this only after the value has been validated. */
        public Call arg(String name, Object validatedValue) {
            args.put(name, validatedValue);
            return this;
        }

        /** Logs a successful call and returns the result unchanged. */
        public <T> T ok(T result) {
            log.info("tool_call tool={} args={} outcome=ok duration_ms={}", tool, formatArgs(), durationMillis());
            return result;
        }

        /** Logs a failed call and returns the exception so the caller can rethrow it. */
        public <E extends RuntimeException> E failed(E error) {
            log.info("tool_call tool={} args={} outcome={} duration_ms={} reason={}",
                    tool, formatArgs(), outcomeOf(error), durationMillis(), quote(error.getMessage()));
            return error;
        }

        private long durationMillis() {
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        }

        private String formatArgs() {
            StringJoiner joiner = new StringJoiner(", ", "{", "}");
            args.forEach((name, value) ->
                    joiner.add(name + "=" + (value instanceof Number ? value.toString() : quote(String.valueOf(value)))));
            return joiner.toString();
        }
    }

    private static String outcomeOf(RuntimeException error) {
        if (error instanceof WeatherServiceException weatherError) {
            return weatherError.isClientError() ? "client_error" : "upstream_error";
        }
        return "error";
    }

    /**
     * Unicode line and paragraph separators, and the bidirectional control characters.
     * They can make a viewer show one log line as two, or show its text in another order.
     */
    private static boolean changesTextLayout(char c) {
        return c == '\u2028' || c == '\u2029'
                || c == '\u061C' || c == '\u200E' || c == '\u200F'
                || (c >= '\u202A' && c <= '\u202E')
                || (c >= '\u2066' && c <= '\u2069');
    }

    /** Quotes a value for the log line: no API key, no control characters, bounded length. */
    private String quote(String value) {
        String text = (value == null) ? "" : value;
        if (apiKey != null && !apiKey.isBlank()) {
            text = text.replace(apiKey, "***");
        }
        StringBuilder clean = new StringBuilder(Math.min(text.length(), MAX_FIELD_LENGTH) + 2).append('"');
        for (int i = 0; i < text.length() && i < MAX_FIELD_LENGTH; i++) {
            char c = text.charAt(i);
            if (Character.isISOControl(c) || changesTextLayout(c)) {
                clean.append(' ');
            } else if (c == '"' || c == '\\') {
                clean.append('\\').append(c);
            } else {
                clean.append(c);
            }
        }
        if (text.length() > MAX_FIELD_LENGTH) {
            clean.append("...");
        }
        return clean.append('"').toString();
    }
}
