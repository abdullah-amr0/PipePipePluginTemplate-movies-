package com.abdullah.movies.provider;

import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.util.Html;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;
import com.abdullah.movies.util.Wp;

import org.schabi.newpipe.extractor.downloader.Downloader;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fushaar: movies and series. Episodes embed anafast directly, while movies go through the
 * AlbaPlayer wrapper, which exposes five servers (MP4Plus, AnaFast, Vidoba, VidSpeed, OK).
 */
public final class FushaarProvider extends WpProvider {

    public static final String ID = "fushaar";
    public static final String DEFAULT_BASE = "https://fushar.online";

    private static final Pattern POST_ID = Pattern.compile("postid-(\\d+)");
    private static final Pattern EMBED_PATH =
            Pattern.compile("(?:https?://[^/\"]+)?/embed/(\\d+)/?");

    public FushaarProvider(final String baseUrl) {
        super(baseUrl, DEFAULT_BASE);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Fushaar";
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) throws Exception {
        final String pageUrl = Urls.https(mediaId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط عنصر Fushaar غير صالح.");
        }
        final String html = Http.body(downloader, pageUrl, Wp.headers(base() + "/"));

        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();
        details.title = firstNonEmpty(titleHint, Wp.h1(html), Wp.titleTag(html));
        details.poster = Wp.ogImage(html);
        details.description = Wp.description(html);

        final List<String> embeds = new ArrayList<>();
        final Set<String> seen = new LinkedHashSet<>();

        String embedPage = null;
        for (final String iframe : iframes(html)) {
            if (iframe.contains("/embed/")) {
                embedPage = iframe;
                break;
            }
        }
        if (embedPage == null) {
            final String id = postId(html);
            if (id != null) {
                embedPage = base() + "/embed/" + id + "/";
            }
        }
        if (embedPage != null) {
            try {
                final String embedHtml = Http.body(downloader, embedPage,
                        Wp.headers(pageUrl));
                for (final String iframe : iframes(embedHtml)) {
                    if (isAlba(iframe)) {
                        for (int server = 1; server <= 5; server++) {
                            try {
                                final String servUrl = withServer(iframe, server);
                                final String servHtml = Http.body(downloader, servUrl,
                                        Wp.headers(pageUrl));
                                final String active = firstIframe(servHtml);
                                if (active != null && seen.add(active)) {
                                    embeds.add(active);
                                }
                            } catch (final Exception ignored) {
                                // one broken server must not hide the rest
                            }
                        }
                    } else if (seen.add(iframe)) {
                        embeds.add(iframe);
                    }
                }
            } catch (final Exception ignored) {
                // fall through to direct page embeds
            }
        }

        for (final String iframe : iframes(html)) {
            if (!iframe.contains("/embed/") && seen.add(iframe)) {
                embeds.add(iframe);
            }
        }
        addEmbeds(downloader, embeds, pageUrl, details);
        return details;
    }

    private static boolean isAlba(final String url) {
        return url != null && (url.contains("aflamy") || url.contains("albaplayer"));
    }

    private static String withServer(final String url, final int server) {
        final int query = url.indexOf('?');
        final String base = query < 0 ? url : url.substring(0, query);
        return base + "?serv=" + server;
    }

    private static String postId(final String html) {
        final Matcher matcher = POST_ID.matcher(html);
        if (matcher.find()) {
            return matcher.group(1);
        }
        final Matcher embed = EMBED_PATH.matcher(html);
        return embed.find() ? embed.group(1) : null;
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
