package com.abdullah.movies.util;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/** URL normalisation and the synthetic URL scheme used for multi source items. */
public final class Urls {

    public static final String HOST = "movieshub.local";
    public static final String BASE = "https://" + HOST;

    private Urls() {
    }

    public static String encode(final String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8.name());
        } catch (final Exception e) {
            return "";
        }
    }

    public static String decode(final String value) {
        try {
            return URLDecoder.decode(value == null ? "" : value, StandardCharsets.UTF_8.name());
        } catch (final Exception e) {
            return value == null ? "" : value;
        }
    }

    public static String b64(final String value) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
    }

    public static String unb64(final String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        try {
            int pad = (4 - value.length() % 4) % 4;
            final StringBuilder padded = new StringBuilder(value);
            for (int i = 0; i < pad; i++) {
                padded.append('=');
            }
            return new String(Base64.getUrlDecoder().decode(padded.toString()),
                    StandardCharsets.UTF_8);
        } catch (final Exception e) {
            return "";
        }
    }

    /** Only https links may reach the player; protocol relative links are upgraded. */
    public static String https(final String raw) {
        if (raw == null) {
            return null;
        }
        String url = raw.trim();
        if (url.isEmpty()) {
            return null;
        }
        if (url.startsWith("//")) {
            url = "https:" + url;
        } else if (url.startsWith("http://")) {
            url = "https://" + url.substring(7);
        }
        if (!url.regionMatches(true, 0, "https://", 0, 8)) {
            return null;
        }
        return url;
    }

    public static String resolve(final String baseUrl, final String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.startsWith("//")) {
            return https(value);
        }
        if (value.regionMatches(true, 0, "http://", 0, 7)
                || value.regionMatches(true, 0, "https://", 0, 8)) {
            return https(value);
        }
        try {
            if (value.startsWith("/")) {
                final URI base = new URI(baseUrl);
                value = base.getScheme() + "://" + base.getHost()
                        + (base.getPort() > 0 ? ":" + base.getPort() : "") + value;
            } else {
                // Standard RFC 3986 resolution against the full document URL, so a
                // relative segment next to master.txt becomes dir/segment, not
                // master.txt/segment.
                value = new URI(baseUrl).resolve(value).toString();
            }
            return https(value);
        } catch (final Exception e) {
            return null;
        }
    }

    public static Map<String, String> query(final String rawQuery) {
        final Map<String, String> out = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return out;
        }
        for (final String part : rawQuery.split("&")) {
            final int eq = part.indexOf('=');
            if (eq < 0) {
                out.put(decode(part), "");
            } else {
                out.put(decode(part.substring(0, eq)), decode(part.substring(eq + 1)));
            }
        }
        return out;
    }

    public static String extension(final String url) {
        final String path = pathOf(url);
        final int slash = path.lastIndexOf('/');
        final int dot = path.lastIndexOf('.');
        return dot > slash ? path.substring(dot + 1).toLowerCase(java.util.Locale.ROOT) : "";
    }

    public static String pathOf(final String url) {
        int end = url.length();
        final int query = url.indexOf('?');
        if (query >= 0) {
            end = Math.min(end, query);
        }
        final int fragment = url.indexOf('#');
        if (fragment >= 0) {
            end = Math.min(end, fragment);
        }
        return url.substring(0, end);
    }

    public static String hostOf(final String url) {
        try {
            return new URI(url).getHost();
        } catch (final Exception e) {
            return null;
        }
    }

    public static String relative(final String url) {
        try {
            final URI uri = new URI(url);
            final String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            final String query = uri.getRawQuery();
            return query == null || query.isEmpty() ? path : path + "?" + query;
        } catch (final Exception e) {
            return url;
        }
    }
}
