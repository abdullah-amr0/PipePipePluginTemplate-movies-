package com.abdullah.movies;

import com.abdullah.movies.util.Urls;

import java.net.URI;
import java.util.Map;

/**
 * Builds and parses the synthetic URLs of multi source items.
 *
 * <pre>
 * stream:   https://movieshub.local/v/{provider}/{base64(id)}?s={base64(series)}&amp;n=title
 * playlist: https://movieshub.local/l/{provider}/{base64(series)}?n=title&amp;p=poster
 * </pre>
 *
 * They are never fetched: they only carry stable identities between the search screen and
 * the extractors, like the ids of regular services.
 */
public final class SourceUrls {

    public static final String HOST = Urls.HOST;
    public static final String BASE = Urls.BASE;

    private SourceUrls() {
    }

    public static boolean isSourceUrl(final String url) {
        return url != null && HOST.equalsIgnoreCase(Urls.hostOf(url));
    }

    public static String streamUrl(final String provider, final String id,
                                   final String seriesId, final String title) {
        final StringBuilder url = new StringBuilder(Urls.BASE)
                .append("/v/").append(provider).append('/').append(Urls.b64(id));
        final StringBuilder query = new StringBuilder();
        if (seriesId != null && !seriesId.isEmpty()) {
            query.append("s=").append(Urls.b64(seriesId));
        }
        if (title != null && !title.isEmpty()) {
            if (query.length() > 0) {
                query.append('&');
            }
            query.append("n=").append(Urls.encode(title));
        }
        return query.length() == 0 ? url.toString() : url.append('?').append(query).toString();
    }

    public static String playlistUrl(final String provider, final String id,
                                     final String title, final String poster) {
        final StringBuilder url = new StringBuilder(Urls.BASE)
                .append("/l/").append(provider).append('/').append(Urls.b64(id));
        final StringBuilder query = new StringBuilder();
        if (title != null && !title.isEmpty()) {
            query.append("n=").append(Urls.encode(title));
        }
        if (poster != null && !poster.isEmpty()) {
            if (query.length() > 0) {
                query.append('&');
            }
            query.append("p=").append(Urls.encode(poster));
        }
        return query.length() == 0 ? url.toString() : url.append('?').append(query).toString();
    }

    public static Ref parseStream(final String url) throws Exception {
        return parse(url, "/v/");
    }

    public static Ref parsePlaylist(final String url) throws Exception {
        return parse(url, "/l/");
    }

    private static Ref parse(final String url, final String prefix) throws Exception {
        final URI uri = new URI(url);
        if (!HOST.equalsIgnoreCase(uri.getHost())) {
            throw new IllegalArgumentException("Not a MoviesHub source URL: " + url);
        }
        final String path = uri.getPath() == null ? "" : uri.getPath();
        if (!path.startsWith(prefix)) {
            throw new IllegalArgumentException("Unexpected MoviesHub URL: " + url);
        }
        final String[] parts = path.substring(prefix.length()).split("/");
        if (parts.length < 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
            throw new IllegalArgumentException("Incomplete MoviesHub URL: " + url);
        }
        final Map<String, String> query = Urls.query(uri.getRawQuery());
        final String id = Urls.unb64(parts[1]);
        if (id.isEmpty()) {
            throw new IllegalArgumentException("Invalid MoviesHub id: " + url);
        }
        final String seriesId = Urls.unb64(query.get("s"));
        // Urls.query() already decodes values; decoding again would corrupt titles that
        // contain a literal percent sign.
        return new Ref(parts[0], id, seriesId, query.get("n"), query.get("p"));
    }

    public static final class Ref {
        public final String providerId;
        public final String id;
        public final String seriesId;
        public final String title;
        public final String poster;

        Ref(final String providerId, final String id, final String seriesId,
            final String title, final String poster) {
            this.providerId = providerId;
            this.id = id;
            this.seriesId = seriesId;
            this.title = title;
            this.poster = poster;
        }
    }
}
