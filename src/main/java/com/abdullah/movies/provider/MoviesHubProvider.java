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
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;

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
                             final String seriesId, final String titleHint)
            throws Exception {
        final String url = baseUrl + "/movie/" + mediaId;
        final Response response = Http.get(downloader, url, null);
        final int status = response.responseCode();
        if (status < 200 || status >= 300) {
            throw new Http.HttpException(url, status);
        }
        final JsonObject data = JsonParser.object().from(response.responseBody());
        final String backendError = data.getString("error", "");
        if (!backendError.trim().isEmpty()) {
            throw new IllegalStateException(backendError.trim());
        }

        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();
        details.title = Text.empty(titleHint) ? data.getString("title", "Movie")
                : titleHint;
        details.description = data.getString("description", "");
        details.poster = Urls.https(normalizePoster(data.getString("poster", "")));
        details.durationSeconds = Text.durationSeconds(data.get("duration"));

        final JsonArray streams = data.getArray("streams");
        if (streams != null) {
            int index = 0;
            for (int i = 0; i < streams.size(); i++) {
                final Object raw = streams.get(i);
                if (!(raw instanceof JsonObject)) {
                    continue;
                }
                final JsonObject stream = (JsonObject) raw;
                final String streamUrl = Urls.https(stream.getString("url", ""));
                if (streamUrl == null) {
                    continue;
                }
                if (HlsExposure.looksLikeHls(streamUrl)) {
                    if (!HlsExposure.expose(downloader, streamUrl, null, displayName(),
                            details) && Text.empty(details.hlsUrl)) {
                        details.hlsUrl = streamUrl;
                    }
                    continue;
                }
                final String quality = Text.empty(stream.getString("quality", ""))
                        ? "Auto" : stream.getString("quality", "").trim();
                final VideoStream video = MediaDetails.video("mh" + index++, streamUrl,
                        quality, null, displayName());
                if (video != null) {
                    details.videoStreams.add(video);
                }
            }
        }

        final JsonArray subtitles = data.getArray("subtitles");
        if (subtitles != null) {
            int index = 0;
            for (int i = 0; i < subtitles.size(); i++) {
                final Object raw = subtitles.get(i);
                if (!(raw instanceof JsonObject)) {
                    continue;
                }
                final JsonObject subtitle = (JsonObject) raw;
                final String subUrl = Urls.https(subtitle.getString("url", ""));
                final String lang = subtitle.getString("lang", "ar").trim();
                if (subUrl == null || lang.isEmpty()) {
                    continue;
                }
                try {
                    final String format = subtitle.getString("format", "").toLowerCase();
                    final MediaFormat mediaFormat = format.contains("vtt")
                            || subUrl.toLowerCase().contains(".vtt")
                            ? MediaFormat.VTT : MediaFormat.SRT;
                    details.subtitles.add(new SubtitlesStream.Builder()
                            .setId("mh_sub_" + index++)
                            .setContent(subUrl, true)
                            .setMediaFormat(mediaFormat)
                            .setLanguageCode(lang)
                            .setAutoGenerated(false)
                            .build());
                } catch (final Exception ignored) {
                    // skip malformed subtitle
                }
            }
        }
        details.hlsUrl = details.hlsUrl == null ? "" : details.hlsUrl;
        if (details.videoStreams.isEmpty() && Text.empty(details.hlsUrl)) {
            throw new IllegalStateException("لم يُرجع MoviesHub ملفًا قابلًا للتشغيل.");
        }
        return details;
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
