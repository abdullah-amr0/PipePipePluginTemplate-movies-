package com.abdullah.movies;

import com.abdullah.movies.util.Urls;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Builds and parses the synthetic URLs of multi source items.
 *
 * <pre>
 * single stream:   https://movieshub.local/v/{provider}/{base64(id)}?s={base64(series)}&amp;n=title
 * single playlist: https://movieshub.local/l/{provider}/{base64(series)}?n=title&amp;p=poster
 * merged stream:   https://movieshub.local/v/multi/{base64(refs)}?n=title
 * merged playlist: https://movieshub.local/l/multi/{base64(refs)}?n=title&amp;p=poster
 * </pre>
 *
 * <p>A merged URL carries every provider/edition that has the same title so the player
 * extractors can expose all of them as one stream with switchable source tracks.</p>
 */
public final class SourceUrls {

    public static final String HOST = Urls.HOST;
    public static final String BASE = Urls.BASE;
    private static final String MULTI = "multi";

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

    /** URL of one movie / episode that aggregates every ref. */
    public static String multiStreamUrl(final List<Ref> refs, final String title) {
        final StringBuilder url = new StringBuilder(Urls.BASE)
                .append("/v/").append(MULTI).append('/').append(encodeRefs(refs));
        if (title != null && !title.isEmpty()) {
            url.append("?n=").append(Urls.encode(title));
        }
        return url.toString();
    }

    /** URL of one series playlist that aggregates every provider's series. */
    public static String multiPlaylistUrl(final List<Ref> refs, final String title,
                                          final String poster) {
        final StringBuilder url = new StringBuilder(Urls.BASE)
                .append("/l/").append(MULTI).append('/').append(encodeRefs(refs));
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

    public static String titleHint(final String url) {
        try {
            final URI uri = new URI(url);
            return Urls.query(uri.getRawQuery()).get("n");
        } catch (final Exception e) {
            return null;
        }
    }

    public static String posterHint(final String url) {
        try {
            final URI uri = new URI(url);
            return Urls.query(uri.getRawQuery()).get("p");
        } catch (final Exception e) {
            return null;
        }
    }

    public static List<Ref> parseStream(final String url) throws Exception {
        return parse(url, "/v/");
    }

    public static List<Ref> parsePlaylist(final String url) throws Exception {
        return parse(url, "/l/");
    }

    private static List<Ref> parse(final String url, final String prefix) throws Exception {
        final URI uri = new URI(url);
        if (!HOST.equalsIgnoreCase(uri.getHost())) {
            throw new IllegalArgumentException("Not a MoviesHub source URL: " + url);
        }
        final String path = uri.getPath() == null ? "" : uri.getPath();
        if (!path.startsWith(prefix)) {
            throw new IllegalArgumentException("Unexpected MoviesHub URL: " + url);
        }
        final String rest = path.substring(prefix.length());
        final Map<String, String> query = Urls.query(uri.getRawQuery());
        if (rest.startsWith(MULTI + "/")) {
            final String token = rest.substring(MULTI.length() + 1);
            final List<Ref> refs = decodeRefs(Urls.unb64(token));
            if (refs.isEmpty()) {
                throw new IllegalArgumentException("Invalid MoviesHub refs: " + url);
            }
            return refs;
        }
        final String[] parts = rest.split("/");
        if (parts.length < 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
            throw new IllegalArgumentException("Incomplete MoviesHub URL: " + url);
        }
        final String id = Urls.unb64(parts[1]);
        if (id.isEmpty()) {
            throw new IllegalArgumentException("Invalid MoviesHub id: " + url);
        }
        final Ref ref = new Ref(parts[0], id, Urls.unb64(query.get("s")),
                query.get("n"), query.get("p"), "");
        return Collections.singletonList(ref);
    }

    private static String encodeRefs(final List<Ref> refs) {
        final StringBuilder payload = new StringBuilder();
        for (final Ref ref : refs) {
            if (ref == null || ref.providerId == null || ref.id == null) {
                continue;
            }
            if (payload.length() > 0) {
                payload.append('\n');
            }
            payload.append(ref.providerId).append('\t')
                    .append(Urls.b64(ref.id)).append('\t')
                    .append(Urls.b64(ref.seriesId == null ? "" : ref.seriesId)).append('\t')
                    .append(Urls.b64(ref.title == null ? "" : ref.title)).append('\t')
                    .append(Urls.b64(ref.edition == null ? "" : ref.edition));
        }
        return Urls.b64(payload.toString());
    }

    private static List<Ref> decodeRefs(final String payload) {
        final List<Ref> refs = new ArrayList<>();
        if (payload == null || payload.isEmpty()) {
            return refs;
        }
        for (final String line : payload.split("\n")) {
            if (line.isEmpty()) {
                continue;
            }
            final String[] fields = line.split("\t", -1);
            if (fields.length < 2 || fields[0].isEmpty()) {
                continue;
            }
            final String id = Urls.unb64(fields[1]);
            if (id.isEmpty()) {
                continue;
            }
            final String seriesId = fields.length > 2 ? emptyToNull(Urls.unb64(fields[2])) : null;
            final String title = fields.length > 3 ? emptyToNull(Urls.unb64(fields[3])) : null;
            final String edition = fields.length > 4 ? Urls.unb64(fields[4]) : "";
            refs.add(new Ref(fields[0], id, seriesId, title, null, edition));
        }
        return refs;
    }

    private static String emptyToNull(final String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    public static final class Ref {
        public final String providerId;
        public final String id;
        public final String seriesId;
        public final String title;
        public final String poster;
        /** Edition label shown next to the provider in the audio menu (e.g. مدبلج مصري). */
        public final String edition;

        public Ref(final String providerId, final String id, final String seriesId,
                   final String title, final String poster, final String edition) {
            this.providerId = providerId;
            this.id = id;
            this.seriesId = seriesId;
            this.title = title;
            this.poster = poster;
            this.edition = edition == null ? "" : edition;
        }
    }
}
