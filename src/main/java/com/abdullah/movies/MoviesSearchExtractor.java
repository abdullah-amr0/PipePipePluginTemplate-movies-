package com.abdullah.movies;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler;
import org.schabi.newpipe.extractor.search.SearchExtractor;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.ListExtractor;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class MoviesSearchExtractor extends SearchExtractor {

    private JsonArray results = new JsonArray();

    public MoviesSearchExtractor(final MoviesService service,
                                 final SearchQueryHandler queryHandler) {
        super(service, queryHandler);
    }

    @Override
    public void onFetchPage(final Downloader downloader) throws IOException, ExtractionException {
        final String query = URLEncoder.encode(getSearchString(),
                StandardCharsets.UTF_8.name());
        final String url = getService().getBaseUrl() + "/search?q=" + query;

        try {
            String body = downloader.get(url).responseBody().trim();
            if (body.startsWith("[")) {
                results = JsonParser.array().from(body);
            } else {
                // Backwards/forwards compatible with { "results": [...] }.
                final JsonObject object = JsonParser.object().from(body);
                results = object.getArray("results");
            }
        } catch (final Exception e) {
            throw new ExtractionException("Failed to search MoviesHub", e);
        }
    }

    @Override
    protected ListExtractor.InfoItemsPage<InfoItem> getInitialPageInternal() {
        final List<InfoItem> items = new ArrayList<>();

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

            String title = movie.getString("title", "Untitled");
            if (title == null || title.trim().isEmpty()) {
                title = "Untitled";
            }

            final String url = getService().getBaseUrl() + "/movie/" + id;
            final StreamInfoItem item = new StreamInfoItem(
                    getServiceId(), url, title.trim(), StreamType.VIDEO_STREAM);

            final String poster = posterUrl(movie.getString("poster", ""));
            if (!poster.isEmpty()) {
                item.setThumbnailUrl(poster);
            }
            items.add(item);
        }

        return new ListExtractor.InfoItemsPage<>(items, null, Collections.emptyList());
    }

    @Override
    protected ListExtractor.InfoItemsPage<InfoItem> getPageInternal(final Page page) {
        return ListExtractor.InfoItemsPage.emptyPage();
    }

    private static String posterUrl(final String rawPoster) {
        if (rawPoster == null) {
            return "";
        }
        String poster = rawPoster.trim();
        if (poster.startsWith("//")) {
            return "https:" + poster;
        }
        if (poster.startsWith("/")) {
            return "https://image.tmdb.org/t/p/w500" + poster;
        }
        return poster.regionMatches(true, 0, "https://", 0, 8) ? poster : "";
    }
}
