package com.abdullah.movies.provider;

import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.util.Html;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;
import com.abdullah.movies.util.Wp;

import org.schabi.newpipe.extractor.downloader.Downloader;

import java.util.ArrayList;
import java.util.List;

/** Akwam: watch page lists every mirror as a {@code .server-btn[data-link]}. */
public final class AkwamProvider extends WpProvider {

    public static final String ID = "akwam";
    public static final String DEFAULT_BASE = "https://akwams.my";

    public AkwamProvider(final String baseUrl) {
        super(baseUrl, DEFAULT_BASE);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Akwam";
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) throws Exception {
        final String pageUrl = Urls.https(mediaId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط عنصر Akwam غير صالح.");
        }
        final String watch = Wp.watchUrl(pageUrl);
        final String html = Http.body(downloader, watch, Wp.headers(pageUrl));

        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();
        details.title = firstNonEmpty(titleHint, Wp.h1(html), Wp.titleTag(html));
        details.poster = Wp.ogImage(html);
        details.description = Wp.description(html);

        final List<String> embeds = new ArrayList<>(attrs(html,
                "<button[^>]*class=\"[^\"]*server-btn[^\"]*\"[^>]*>", "data-link"));
        embeds.addAll(iframes(html));
        addEmbeds(downloader, embeds, watch, details);
        return details;
    }

    private static String firstNonEmpty(final String... values) {
        for (final String value : values) {
            if (!Text.empty(value)) {
                return Html.text(value);
            }
        }
        return "";
    }
}
