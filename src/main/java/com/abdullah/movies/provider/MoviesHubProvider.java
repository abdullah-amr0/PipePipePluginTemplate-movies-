package com.abdullah.movies.provider;

import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.model.MediaItem;
import com.abdullah.movies.model.SeriesDetails;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import org.schabi.newpipe.extractor.downloader.Downloader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The original MoviesHub source (TMDB + archive.org/Jellyfin through the worker).
 * Its items keep real worker URLs so the existing stream extractor continues to work.
 */
public final class MoviesHubProvider implements Provider {

    public static final String ID = "movieshub";

    private final String baseUrl;

    public MoviesHubProvider(final String baseUrl) {
        this.baseUrl = baseUrl;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "MoviesHub";
    }

    @Override
    public List<MediaItem> search(final Downloader downloader, final String query) throws Exception {
        final String body = Http.body(downloader,
                baseUrl + "/search?q=" + Urls.encode(query), null);
        final String trimmed = body.trim();
        JsonArray results;
        if (trimmed.startsWith("[")) {
            results = JsonParser.array().from(trimmed);
        } else {
            final JsonObject object = JsonParser.object().from(trimmed);
            results = object.getArray("results");
        }
        if (results == null) {
            return Collections.emptyList();
        }

        final List<MediaItem> items = new ArrayList<>();
        for (int i = 0; i < results.size(); i++) {
            final Object raw = results.get(i);
            if (!(raw instanceof JsonObject)) {
                continue;
            }
            final JsonObject movie = (JsonObject) raw;
            final Object id = movie.get("id");
            if (id == null || !String.valueOf(id).matches("\\d+")) {
                continue;
            }
            String title = Text.clean(movie.getString("title", "Untitled"));
            if (title.isEmpty()) {
                title = "Untitled";
            }
            final String poster = Urls.https(normalizePoster(movie.getString("poster", "")));
            items.add(new MediaItem(id(), String.valueOf(id), title, poster,
                    movie.getString("year", ""), MediaItem.MOVIE,
                    baseUrl + "/movie/" + id));
        }
        return items;
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) {
        throw new UnsupportedOperationException("MoviesHub items use the legacy extractor");
    }

    @Override
    public SeriesDetails series(final Downloader downloader, final String seriesId,
                                final String titleHint) {
        throw new UnsupportedOperationException("MoviesHub does not provide series");
    }

    private static String normalizePoster(final String raw) {
        if (raw == null) {
            return null;
        }
        String poster = raw.trim();
        if (poster.startsWith("//")) {
            return "https:" + poster;
        }
        if (poster.startsWith("/")) {
            return "https://image.tmdb.org/t/p/w500" + poster;
        }
        return poster;
    }
}
