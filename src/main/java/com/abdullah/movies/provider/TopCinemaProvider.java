package com.abdullah.movies.provider;

import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.util.Html;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;
import com.abdullah.movies.util.Wp;

import org.schabi.newpipe.extractor.downloader.Downloader;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TopCinema: the watch page renders a server switcher and fetches each host through an AJAX
 * endpoint. Requesting every server gives VideoTube, OkStream, UpDown, Doodstream, Byse,
 * Firestream and LuluStream for the same title.
 */
public final class TopCinemaProvider extends WpProvider {

    public static final String ID = "topcinema";
    public static final String DEFAULT_BASE = "https://topcineema.com";

    private static final Pattern SERVER_ITEM =
            Pattern.compile("<li[^>]*class=\"[^\"]*server--item[^\"]*\"[^>]*>",
                    Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    public TopCinemaProvider(final String baseUrl) {
        super(baseUrl, DEFAULT_BASE);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "TopCinema";
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) throws Exception {
        final String pageUrl = Urls.https(mediaId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط عنصر TopCinema غير صالح.");
        }
        final String watch = Wp.watchUrl(pageUrl);
        final String html = Http.body(downloader, watch, Wp.headers(pageUrl));

        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();
        details.title = firstNonEmpty(titleHint, Wp.h1(html), Wp.titleTag(html));
        details.poster = Wp.ogImage(html);
        details.description = Wp.description(html);

        final List<String> embeds = new ArrayList<>(iframes(html));
        final Set<String> seen = new LinkedHashSet<>(embeds);

        String id = null;
        final Map<String, String> servers = new LinkedHashMap<>();
        final Matcher items = SERVER_ITEM.matcher(html);
        while (items.find()) {
            final String attributes = items.group(0);
            final String itemId = Html.attr(attributes, "data-id");
            final String server = Html.attr(attributes, "data-server");
            if (id == null && !Text.empty(itemId)) {
                id = itemId.trim();
            }
            if (!Text.empty(itemId) && !Text.empty(server)) {
                servers.put(server.trim(), itemId.trim());
            }
        }
        if (id != null) {
            final String endpoint = base()
                    + "/wp-content/themes/movies2023/Ajaxat/Single/Server.php";
            for (final Map.Entry<String, String> entry : servers.entrySet()) {
                try {
                    final Map<String, String> form = new LinkedHashMap<>();
                    form.put("id", entry.getValue());
                    form.put("i", entry.getKey());
                    final Map<String, String> headers = new LinkedHashMap<>();
                    headers.put("X-Requested-With", "XMLHttpRequest");
                    headers.put("Origin", base());
                    headers.put("Referer", watch);
                    headers.put("Accept-Language", "ar");
                    final String response = Http.postForm(downloader, endpoint, form, headers);
                    for (final String iframe : iframes(response)) {
                        if (seen.add(iframe)) {
                            embeds.add(iframe);
                        }
                    }
                } catch (final Exception ignored) {
                    // the other servers still play
                }
            }
        }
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
