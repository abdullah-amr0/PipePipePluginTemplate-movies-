package com.abdullah.movies.provider;

import com.abdullah.movies.model.EpisodeRef;
import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.model.MediaItem;
import com.abdullah.movies.model.SeriesDetails;
import com.abdullah.movies.util.Html;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;

import org.schabi.newpipe.extractor.downloader.Downloader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Aflaam (aflaam.com): an Arabic catalogue of foreign, Arabic and Indian movies and series
 * with direct MP4 quality links (1080p/720p/480p/360p).
 *
 * <p>The site is not WordPress: search results are plain HTML cards, a title page lists one
 * {@code /watch/...} link per quality, and each watch page embeds a {@code <video>} tag whose
 * {@code <source>} entries are the direct files. Series pages list their episodes, and every
 * episode page again carries the same watch links.</p>
 */
public final class AflaamProvider implements Provider {

    public static final String ID = "aflaam";
    public static final String DEFAULT_BASE = "https://aflaam.com";

    private static final Pattern ITEM = Pattern.compile(
            "<div class=\"[^\"]*\\bitem\\b[^\"]*\"[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE = Pattern.compile(
            "<h1[^>]*>(.*?)</h1>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE_TAG = Pattern.compile(
            "<title[^>]*>(.*?)</title>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern META_DESCRIPTION = Pattern.compile(
            "<meta[^>]*name=\"description\"[^>]*content=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern YEAR = Pattern.compile(
            "سنة\\s*الإنتاج\\s*:\\s*(\\d{4})");
    private static final Pattern SOURCE_TAG = Pattern.compile(
            "<source[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern WATCH_TAG = Pattern.compile(
            "<a[^>]*href=\"([^\"]*/watch/[^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern EPISODE_TAG = Pattern.compile(
            "<a[^>]*href=\"([^\"]*/episode/[^\"]+)\"[^>]*>(.*?)</a>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern EP_NUMBER = Pattern.compile(
            "class=\"font-size-50\"[^>]*>\\s*(\\d+)\\s*<", Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_EPISODE = Pattern.compile(
            "الحلقة-(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_EPISODE_WORD = Pattern.compile(
            "الحلقة\\s*(\\d+)", Pattern.CASE_INSENSITIVE);

    private final String baseUrl;

    public AflaamProvider(final String baseUrl) {
        String base = Text.empty(baseUrl) ? DEFAULT_BASE : baseUrl.trim();
        if (Urls.https(base) == null) {
            base = DEFAULT_BASE;
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        this.baseUrl = base;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Aflaam";
    }

    private Map<String, String> headers() {
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept-Language", "ar,en;q=0.8");
        headers.put("Referer", baseUrl + "/");
        return headers;
    }

    @Override
    public List<MediaItem> search(final Downloader downloader, final String rawQuery)
            throws Exception {
        final String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) {
            return Collections.emptyList();
        }
        final String html = Http.body(downloader,
                baseUrl + "/search?q=" + Urls.encode(query), headers());
        final String[] parts = ITEM.split(html);
        final Map<String, MediaItem> items = new LinkedHashMap<>();
        for (int i = 1; i < parts.length; i++) {
            final String chunk = parts[i];
            final String rawHref = Html.first(chunk,
                    "href=\"([^\"]+/(?:movie|series)/[^\"]+)\"");
            final String href = Urls.resolve(baseUrl + "/", rawHref);
            if (href == null || (!href.contains("/movie/") && !href.contains("/series/"))) {
                continue;
            }
            final String title = Html.text(Html.first(chunk,
                    "<h3[^>]*class=\"[^\"]*entry-title[^\"]*\"[^>]*>(.*?)</h3>"));
            if (title.isEmpty() || items.containsKey(href)) {
                continue;
            }
            String poster = Html.first(chunk,
                    "<picture[^>]*>\\s*<img[^>]*src=\"([^\"]+)\"");
            if (poster == null) {
                poster = Html.first(chunk, "<img[^>]*src=\"([^\"]+)\"");
            }
            poster = Urls.resolve(baseUrl + "/", poster);
            final int kind = href.contains("/series/") ? MediaItem.SERIES : MediaItem.MOVIE;
            items.put(href, new MediaItem(ID, href, title, poster, null, kind, null));
        }
        return new ArrayList<>(items.values());
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) throws Exception {
        final String pageUrl = Urls.https(mediaId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط عنصر Aflaam غير صالح.");
        }
        final String html = Http.body(downloader, pageUrl, headers());

        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();
        final String heading = pageTitle(html);
        details.title = Text.empty(titleHint) ? heading : titleHint;
        details.poster = poster(html);
        details.description = description(html);

        final Set<String> watchPages = new LinkedHashSet<>();
        if (pageUrl.contains("/watch/")) {
            watchPages.add(pageUrl);
        } else {
            final Matcher watch = WATCH_TAG.matcher(html);
            while (watch.find() && watchPages.size() < 10) {
                final String url = Urls.resolve(pageUrl, Html.decode(watch.group(1)));
                if (url != null) {
                    watchPages.add(url);
                }
            }
        }
        if (watchPages.isEmpty()) {
            throw new IllegalStateException("لا توجد روابط مشاهدة متاحة لهذا العنصر على Aflaam.");
        }

        final Map<String, String> streamHeaders = new LinkedHashMap<>();
        streamHeaders.put("Referer", baseUrl + "/");
        streamHeaders.put("User-Agent", Http.CHROME_UA);

        final Set<String> seen = new LinkedHashSet<>();
        int index = 0;
        for (final String watchPage : watchPages) {
            final String watchHtml;
            try {
                watchHtml = Http.body(downloader, watchPage, headers());
            } catch (final Exception ignored) {
                continue;
            }
            final Matcher sources = SOURCE_TAG.matcher(watchHtml);
            while (sources.find()) {
                final String tag = sources.group();
                final String raw = Html.attr(tag, "src");
                final String url = Urls.resolve(watchPage, raw);
                if (url == null || !seen.add(url)) {
                    continue;
                }
                if (HlsExposure.looksLikeHls(url)) {
                    if (!HlsExposure.expose(downloader, url, streamHeaders,
                            "Aflaam", details) && Text.empty(details.hlsUrl)) {
                        details.hlsUrl = url;
                        details.manifestHeaders = streamHeaders;
                    }
                    continue;
                }
                // The filename reliably carries the real resolution; the size attribute
                // is sometimes a marketing label ("4K" for a 1080p file).
                String quality = Text.quality(url);
                if (quality.isEmpty()) {
                    quality = Text.quality(Html.attr(tag, "size"));
                }
                if (quality.isEmpty()) {
                    quality = "Auto";
                }
                final org.schabi.newpipe.extractor.stream.VideoStream video =
                        MediaDetails.video("afl" + index++, url, quality,
                                streamHeaders, "Aflaam");
                if (video != null) {
                    details.videoStreams.add(video);
                }
            }
        }
        if (details.videoStreams.isEmpty() && Text.empty(details.hlsUrl)) {
            throw new IllegalStateException("لم تُرجع سيرفرات Aflaam ملفًا قابلًا للتشغيل حاليًا.");
        }
        details.hlsUrl = details.hlsUrl == null ? "" : details.hlsUrl;
        return details;
    }

    @Override
    public SeriesDetails series(final Downloader downloader, final String seriesId,
                                final String titleHint) throws Exception {
        final String pageUrl = Urls.https(seriesId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط المسلسل غير صالح.");
        }
        final String html = Http.body(downloader, pageUrl, headers());

        final SeriesDetails details = new SeriesDetails();
        details.title = firstNonEmpty(pageTitle(html), titleHint);
        details.poster = poster(html);
        details.description = description(html);
        details.uploader = displayName();

        final int season = trailingNumber(details.title);
        final Set<String> seen = new LinkedHashSet<>();
        final Matcher episodes = EPISODE_TAG.matcher(html);
        int fallback = 1;
        while (episodes.find()) {
            final String url = Urls.resolve(pageUrl, Html.decode(episodes.group(1)));
            if (url == null || !seen.add(url)) {
                continue;
            }
            final String inner = episodes.group(2);
            int number = 0;
            final Matcher num = EP_NUMBER.matcher(inner);
            if (num.find()) {
                number = number(num.group(1));
            }
            if (number <= 0) {
                final Matcher urlNum = URL_EPISODE.matcher(Urls.decode(url));
                if (urlNum.find()) {
                    number = number(urlNum.group(1));
                }
            }
            if (number <= 0) {
                number = fallback;
            }
            fallback = number + 1;
            String name = Html.text(inner);
            name = name.replaceFirst("^\\d+\\s*", "").trim();
            final String poster = Html.first(inner, "<img[^>]*src=\"([^\"]+)\"");
            final String label = Text.empty(name)
                    ? "الحلقة " + number
                    : "الحلقة " + number + " - " + name;
            details.episodes.add(new EpisodeRef(url, pageUrl, label,
                    Urls.resolve(pageUrl, poster), season <= 0 ? 1 : season, number, 0));
        }
        Collections.sort(details.episodes, new Comparator<EpisodeRef>() {
            @Override
            public int compare(final EpisodeRef a, final EpisodeRef b) {
                return Integer.compare(a.episode, b.episode);
            }
        });
        if (details.episodes.isEmpty()) {
            throw new IllegalStateException("لم يُعثر على حلقات لهذا المسلسل على Aflaam.");
        }
        return details;
    }

    private String pageTitle(final String html) {
        String value = Html.text(Html.first(html, "<h1[^>]*>(.*?)</h1>"));
        if (value.isEmpty()) {
            value = Html.text(Html.first(html, "<title[^>]*>(.*?)</title>"));
            final int bar = value.indexOf(" | ");
            if (bar > 0) {
                value = value.substring(0, bar).trim();
            }
        }
        value = value.replaceFirst("^(?:مشاهدة|تحميل)\\s+(?:فيلم|مسلسل|انمي|أنمي)\\s+", "");
        return value.trim();
    }

    private String poster(final String html) {
        String raw = Html.first(html,
                "<a[^>]*class=\"[^\"]*movie-poster[^\"]*\"[^>]*>\\s*<img[^>]*src=\"([^\"]+)\"");
        if (raw == null) {
            raw = Html.first(html, "class=\"page-movie-cover\"[^>]*background-image:\\s*url\\(['\"]?([^'\")]+)");
        }
        return Urls.resolve(baseUrl + "/", raw);
    }

    private String description(final String html) {
        String value = Html.text(Html.first(html,
                "<div[^>]*id=\"movie-tab-2\"[^>]*>.*?<div[^>]*class=\"[^\"]*widget-body[^\"]*\"[^>]*>\\s*<p[^>]*>(.*?)</p>"));
        if (value.isEmpty()) {
            value = Html.text(Html.first(html,
                    "<meta[^>]*name=\"description\"[^>]*content=\"([^\"]*)\""));
        }
        return value;
    }

    private static String firstNonEmpty(final String... values) {
        for (final String value : values) {
            if (!Text.empty(value)) {
                return value.trim();
            }
        }
        return "";
    }

    private static int trailingNumber(final String title) {
        if (title == null) {
            return 0;
        }
        final Matcher matcher = Pattern.compile("(?:^|\\s)(\\d{1,2})\\s*$").matcher(title.trim());
        if (matcher.find()) {
            return number(matcher.group(1));
        }
        return 0;
    }

    private static int number(final String value) {
        try {
            return Integer.parseInt(value == null ? "" : value.trim());
        } catch (final Exception e) {
            return 0;
        }
    }
}
