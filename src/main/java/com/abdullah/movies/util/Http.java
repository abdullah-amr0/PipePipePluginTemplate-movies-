package com.abdullah.movies.util;

import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;

import java.util.List;
import java.util.Map;

/** Small helpers around the host supplied {@link Downloader}. */
public final class Http {

    /** A desktop Chrome user agent: most scraped sites reject unknown clients. */
    public static final String CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private Http() {
    }

    public static Response get(final Downloader downloader, final String url,
                               final Map<String, String> headers) throws Exception {
        final Request.Builder builder = Request.newBuilder().get(url);
        builder.setHeader("User-Agent", CHROME_UA);
        builder.setHeader("Accept", "*/*");
        builder.setHeader("Accept-Language", "ar,en;q=0.8");
        if (headers != null) {
            for (final Map.Entry<String, String> header : headers.entrySet()) {
                if (header.getKey() != null && header.getValue() != null) {
                    builder.setHeader(header.getKey(), header.getValue());
                }
            }
        }
        return downloader.execute(builder.build());
    }

    public static Response get(final Downloader downloader, final String url) throws Exception {
        return get(downloader, url, null);
    }

    public static String body(final Downloader downloader, final String url,
                              final Map<String, String> headers) throws Exception {
        final Response response = get(downloader, url, headers);
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new HttpException(url, response.responseCode());
        }
        return response.responseBody();
    }

    /** Sends an application/x-www-form-urlencoded POST, used by the Arabic AJAX endpoints. */
    public static String postForm(final Downloader downloader, final String url,
                                  final Map<String, String> form,
                                  final Map<String, String> headers) throws Exception {
        final StringBuilder body = new StringBuilder();
        if (form != null) {
            for (final Map.Entry<String, String> entry : form.entrySet()) {
                if (body.length() > 0) {
                    body.append('&');
                }
                body.append(encode(entry.getKey())).append('=')
                        .append(encode(entry.getValue()));
            }
        }
        final Request.Builder builder = Request.newBuilder()
                .post(url, body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        builder.setHeader("User-Agent", CHROME_UA);
        builder.setHeader("Accept", "*/*");
        builder.setHeader("Accept-Language", "ar,en;q=0.8");
        builder.setHeader("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        if (headers != null) {
            for (final Map.Entry<String, String> header : headers.entrySet()) {
                if (header.getKey() != null && header.getValue() != null) {
                    builder.setHeader(header.getKey(), header.getValue());
                }
            }
        }
        final Response response = downloader.execute(builder.build());
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new HttpException(url, response.responseCode());
        }
        return response.responseBody();
    }

    private static String encode(final String value) {
        try {
            return java.net.URLEncoder.encode(value == null ? "" : value,
                    java.nio.charset.StandardCharsets.UTF_8.name());
        } catch (final Exception e) {
            return "";
        }
    }

    public static String finalUrl(final Response response, final String fallback) {
        final String latest = response.latestUrl();
        return latest == null || latest.trim().isEmpty() ? fallback : latest.trim();
    }

    public static String origin(final String url) {
        try {
            final java.net.URI uri = new java.net.URI(url);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return "";
            }
            final int port = uri.getPort();
            return uri.getScheme() + "://" + uri.getHost() + (port > 0 ? ":" + port : "");
        } catch (final Exception e) {
            return "";
        }
    }

    public static String host(final String url) {
        try {
            final java.net.URI uri = new java.net.URI(url);
            return uri.getHost() == null ? "" : uri.getHost();
        } catch (final Exception e) {
            return "";
        }
    }

    public static final class HttpException extends Exception {
        public final int statusCode;

        public HttpException(final String url, final int statusCode) {
            super("HTTP " + statusCode + " for " + url);
            this.statusCode = statusCode;
        }
    }

    /** Uses a header map as the downloader expects lists of values. */
    static Map<String, List<String>> asLists(final Map<String, String> headers) {
        final java.util.LinkedHashMap<String, List<String>> out = new java.util.LinkedHashMap<>();
        if (headers != null) {
            for (final Map.Entry<String, String> entry : headers.entrySet()) {
                out.put(entry.getKey(), java.util.Collections.singletonList(entry.getValue()));
            }
        }
        return out;
    }
}
