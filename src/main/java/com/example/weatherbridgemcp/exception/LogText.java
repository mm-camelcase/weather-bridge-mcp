package com.example.weatherbridgemcp.exception;

/**
 * Cleans a value before it goes into a log line. The audit log and
 * {@link GlobalExceptionHandler} both use it. It is in this package because both may use it.
 */
public final class LogText {

    private static final int MAX_FIELD_LENGTH = 200;

    private LogText() {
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
    public static String quote(String value, String apiKey) {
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
