package com.abdullah.movies.util;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Text, quality and language helpers shared by the providers. */
public final class Text {

    private static final Pattern KNOWN_QUALITY = Pattern.compile(
            "(?i)\\b(2160|1440|1080|720|480|360|240)p\\b");
    private static final Pattern FOUR_K = Pattern.compile("(?i)\\b(4k|uhd)\\b");
    private static final Pattern RUNTIME = Pattern.compile(
            "(?:(\\d+)\\s*h)?\\s*(?:(\\d+)\\s*m)?", Pattern.CASE_INSENSITIVE);

    private Text() {
    }

    public static String clean(final String value) {
        if (value == null) {
            return "";
        }
        return value.replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
    }

    public static boolean empty(final String value) {
        return value == null || value.trim().isEmpty();
    }

    public static String quality(final String raw) {
        if (raw == null) {
            return "";
        }
        final Matcher known = KNOWN_QUALITY.matcher(raw);
        if (known.find()) {
            return known.group(1) + "p";
        }
        if (FOUR_K.matcher(raw).find()) {
            return "2160p";
        }
        return "";
    }

    public static int height(final String quality) {
        if (quality == null) {
            return 0;
        }
        final Matcher matcher = Pattern.compile("(\\d{3,4})").matcher(quality);
        try {
            return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    /** Parses {@code 1h 38m}, {@code 71m} or a plain number of minutes. */
    public static long runtimeSeconds(final String raw) {
        if (empty(raw)) {
            return 0;
        }
        final String text = raw.trim().toLowerCase(Locale.ROOT);
        if (text.matches("\\d+")) {
            return Long.parseLong(text) * 60;
        }
        final Matcher matcher = RUNTIME.matcher(text);
        if (!matcher.find()) {
            return 0;
        }
        long seconds = 0;
        if (matcher.group(1) != null) {
            seconds += Long.parseLong(matcher.group(1)) * 3600;
        }
        if (matcher.group(2) != null) {
            seconds += Long.parseLong(matcher.group(2)) * 60;
        }
        return seconds;
    }

    public static long durationSeconds(final Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Number) {
            final long seconds = ((Number) value).longValue();
            return seconds > 0 ? seconds : 0;
        }
        final String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return 0;
        }
        if (text.matches("\\d+")) {
            return Long.parseLong(text);
        }
        final String[] parts = text.split(":");
        if (parts.length == 2 || parts.length == 3) {
            try {
                long total = 0;
                for (final String part : parts) {
                    total = total * 60 + Long.parseLong(part.trim());
                }
                return total;
            } catch (final NumberFormatException ignored) {
                return 0;
            }
        }
        return runtimeSeconds(text);
    }
}
