package com.abdullah.movies.util;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Normalises video resolutions for PipePipe's quality selector.
 *
 * <p>PipePipe sorts video streams with a comparator that parses each resolution string as a
 * number. Its parser throws {@link NumberFormatException} for values such as
 * {@code "Auto"}, {@code "Unknown"} or an empty string, and the comparator reacts by
 * returning {@code 1} for both compare(a, b) and compare(b, a). That breaks the comparator
 * contract and TimSort crashes with
 * {@code IllegalArgumentException: Comparison method violates its general contract!}.
 * Every video stream therefore has to expose a numeric resolution label like
 * {@code "1080p"}.</p>
 */
public final class Resolutions {

    private static final Pattern WXH =
            Pattern.compile("(\\d{3,4})\\s*[x×]\\s*(\\d{3,4})");
    private static final Pattern NUM_P =
            Pattern.compile("(\\d{2,4})\\s*p(?![a-z])");
    private static final Pattern URL_NUM_P =
            Pattern.compile("(?i)(?:^|[^0-9])(\\d{3,4})p(?![0-9a-z])");
    private static final Pattern NUMBER = Pattern.compile("(\\d{3,4})");

    private Resolutions() {
    }

    /**
     * Returns a resolution label accepted by PipePipe's numeric comparator.
     *
     * @param raw    quality/resolution text returned by the provider (may be "Auto")
     * @param height known stream height in pixels, or 0
     * @param url    stream URL, used to recover a quality mentioned in the path
     */
    public static String safe(final String raw, final int height, final String url) {
        String value = fromText(raw);
        if (value == null && height >= 120 && height <= 4320) {
            value = height + "p";
        }
        if (value == null) {
            value = fromUrl(url);
        }
        return value == null ? "720p" : value;
    }

    /** Best-effort extraction of a resolution label from arbitrary quality text. */
    public static String fromText(final String raw) {
        if (raw == null) {
            return null;
        }
        final String text = raw.trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            return null;
        }
        Matcher matcher = WXH.matcher(text);
        if (matcher.find()) {
            final int h = parseInt(matcher.group(2));
            if (h >= 120 && h <= 4320) {
                return h + "p";
            }
        }
        matcher = NUM_P.matcher(text);
        if (matcher.find()) {
            final int h = parseInt(matcher.group(1));
            if (h >= 120 && h <= 4320) {
                return h + "p";
            }
        }
        if (text.contains("8k")) {
            return "4320p";
        }
        if (text.contains("4k") || text.contains("uhd")) {
            return "2160p";
        }
        if (text.contains("2k") || text.contains("qhd")) {
            return "1440p";
        }
        if (text.contains("1080") || text.contains("fhd")
                || text.contains("full hd") || text.contains("fullhd")) {
            return "1080p";
        }
        if (text.contains("720")) {
            return "720p";
        }
        if (text.contains("480")) {
            return "480p";
        }
        if (text.contains("360")) {
            return "360p";
        }
        if (text.contains("240")) {
            return "240p";
        }
        if (text.contains("hd")) {
            return "720p";
        }
        if (text.contains("sd")) {
            return "480p";
        }
        matcher = NUMBER.matcher(text);
        if (matcher.find()) {
            final int h = parseInt(matcher.group(1));
            if (h >= 120 && h <= 4320) {
                return h + "p";
            }
        }
        return null;
    }

    /** Extracts a resolution label mentioned in a stream URL path, or null. */
    public static String fromUrl(final String url) {
        if (url == null) {
            return null;
        }
        int best = 0;
        final Matcher matcher = URL_NUM_P.matcher(url);
        while (matcher.find()) {
            final int h = parseInt(matcher.group(1));
            if (h >= 120 && h <= 4320 && h > best) {
                best = h;
            }
        }
        if (best > 0) {
            return best + "p";
        }
        final String path;
        try {
            path = Urls.pathOf(url);
        } catch (final Exception e) {
            return null;
        }
        final Matcher box = WXH.matcher(path == null ? "" : path);
        if (box.find()) {
            final int h = parseInt(box.group(2));
            if (h >= 120 && h <= 4320) {
                return h + "p";
            }
        }
        return null;
    }

    /** Coarse resolution guess for an HLS variant that only declares its bandwidth. */
    public static String fromBandwidth(final int bandwidth) {
        if (bandwidth >= 8_000_000) {
            return "2160p";
        }
        if (bandwidth >= 4_000_000) {
            return "1440p";
        }
        if (bandwidth >= 2_000_000) {
            return "1080p";
        }
        if (bandwidth >= 900_000) {
            return "720p";
        }
        if (bandwidth >= 400_000) {
            return "480p";
        }
        if (bandwidth >= 180_000) {
            return "360p";
        }
        return "240p";
    }

    private static int parseInt(final String value) {
        try {
            return Integer.parseInt(value);
        } catch (final Exception e) {
            return 0;
        }
    }
}
