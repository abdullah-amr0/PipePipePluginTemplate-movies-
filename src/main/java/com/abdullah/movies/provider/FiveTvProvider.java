package com.abdullah.movies.provider;

import com.abdullah.movies.model.EpisodeRef;
import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.model.MediaItem;
import com.abdullah.movies.model.SeriesDetails;
import com.abdullah.movies.resolver.ResolvedStream;
import com.abdullah.movies.resolver.Resolvers;
import com.abdullah.movies.util.Html;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.Parallel;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;
import com.abdullah.movies.util.Wp;

import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 5TV (فايف تي في): an Arabic movie/series site with both subtitled and dubbed editions.
 *
 * <p>The public domain redirects to a rotating CDN host, so every result is stored relative
 * to the domain and fetched again through the configured entry URL. Playback servers are
 * declared in {@code data-server-url} attributes (StreamHG/minochinos, morencius, Vidmoly
 * and others); supported hosts are resolved by {@link Resolvers}.</p>
 */
public final class FiveTvProvider implements Provider {

    public static final String ID = "5tv";
    public static final String DEFAULT_BASE = "https://5tv.rest";

    private static final Pattern ARTICLE = Pattern.compile(
            "<article\\b([^>]*)>(.*?)</article>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern H1 = Pattern.compile(
            "<h1[^>]*>(.*?)</h1>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern OG_IMAGE = Pattern.compile(
            "<meta[^>]*property=\"og:image\"[^>]*content=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern META_DESCRIPTION = Pattern.compile(
            "<meta[^>]*name=\"description\"[^>]*content=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern SERVER_URL = Pattern.compile(
            "data-server-url=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern IFRAME = Pattern.compile(
            "<iframe[^>]*src=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern EPISODE_CARD = Pattern.compile(
            "<a[^>]*class=\"[^\"]*ftv-series-episode-card(?:__play)?[^\"]*\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern EPISODE_CARD_HREF_FIRST = Pattern.compile(
            "<a[^>]*href=\"([^\"]*/episode/[^\"]+)\"[^>]*class=\"[^\"]*ftv-series-episode-card[^\"]*\"[^>]*>(.*?)</a>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern SEASON_PANEL = Pattern.compile(
            "data-season-panel=\"(\\d+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern EP_NUMBER = Pattern.compile(
            "الحلقة\\s*(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_TAIL_NUMBER = Pattern.compile(
            "-(\\d+)/?$");
    private static final Pattern YEAR = Pattern.compile("\\b(19\\d{2}|20\\d{2})\\b");

    private final String baseUrl;
    private volatile String activeBase;

    public FiveTvProvider(final String baseUrl) {
        String base = Text.empty(baseUrl) ? DEFAULT_BASE : baseUrl.trim();
        if (Urls.https(base) == null) {
            base = DEFAULT_BASE;
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        this.baseUrl = base;
        this.activeBase = base;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "5TV";
    }

    private Map<String, String> headers(final String referer) {
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept-Language", "ar,en;q=0.8");
        if (referer != null && !referer.isEmpty()) {
            headers.put("Referer", referer);
        }
        return headers;
    }

    /** Rewrites a stored item URL onto the current entry domain so redirects stay fresh. */
    private String fetchUrl(final String stored) {
        final String relative = Urls.relative(stored);
        if (relative == null || relative.isEmpty()) {
            return stored;
        }
        final String origin = Http.origin(activeBase);
        if (!origin.isEmpty() && relative.startsWith("/")) {
            return origin + relative;
        }
        return stored;
    }

    private Response fetchPage(final Downloader downloader, final String stored)
            throws Exception {
        final String relative = Urls.relative(stored);
        final String entry = baseUrl + (relative == null ? "" : relative);
        try {
            final Response response = Http.get(downloader, entry, headers(baseUrl + "/"));
            final String origin = Http.origin(Http.finalUrl(response, entry));
            if (!origin.isEmpty()) {
                activeBase = origin;
            }
            return response;
        } catch (final Exception first) {
            final Response response = Http.get(downloader, stored, headers(activeBase + "/"));
            final String origin = Http.origin(Http.finalUrl(response, stored));
            if (!origin.isEmpty()) {
                activeBase = origin;
            }
            return response;
        }
    }

    @Override
    public List<MediaItem> search(final Downloader downloader, final String rawQuery)
            throws Exception {
        final String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) {
            return Collections.emptyList();
        }
        final String lower = query.toLowerCase(Locale.ROOT);
        final boolean wantDubbed = !lower.contains("مدبلج") && !lower.contains("dubbed")
                && !lower.contains("دبلجة");
        final Future<List<Card>> baseFuture = Parallel.submit(
                () -> searchHtml(downloader, query));
        final Future<List<Card>> dubbedFuture = wantDubbed ? Parallel.submit(() -> {
            final List<Card> extra = new ArrayList<>();
            for (final Card card : searchHtml(downloader, query + " مدبلج")) {
                if (card.dubbed() && card.matches(query)) {
                    extra.add(card);
                }
            }
            return extra;
        }) : null;
        final List<Card> cards = new ArrayList<>(
                Parallel.get(baseFuture, 25000, Collections.<Card>emptyList()));
        if (dubbedFuture != null) {
            cards.addAll(Parallel.getQuietly(dubbedFuture, 25000,
                    Collections.<Card>emptyList()));
        }
        final Map<String, Card> movies = new LinkedHashMap<>();
        final Map<String, Card> series = new LinkedHashMap<>();
        for (final Card card : cards) {
            if (card.url == null || card.title.isEmpty()) {
                continue;
            }
            if (card.series) {
                series.putIfAbsent(seriesKey(card.title), card);
            } else {
                movies.putIfAbsent(movieKey(card.title), card);
            }
        }
        final List<MediaItem> items = new ArrayList<>();
        for (final Card card : movies.values()) {
            items.add(new MediaItem(ID, card.url, card.title, card.poster, card.year,
                    MediaItem.MOVIE, null));
        }
        for (final Card card : series.values()) {
            items.add(new MediaItem(ID, card.url, seriesDisplayTitle(card.title),
                    card.poster, card.year, MediaItem.SERIES, null));
        }
        return items;
    }

    private List<Card> searchHtml(final Downloader downloader, final String query)
            throws Exception {
        final String url = baseUrl + "/search/?q=" + Urls.encode(query);
        final Response response = Http.get(downloader, url, headers(baseUrl + "/"));
        final String html = checked(response.responseBody());
        final String origin = Http.origin(Http.finalUrl(response, url));
        if (!origin.isEmpty()) {
            activeBase = origin;
        }
        final List<Card> cards = new ArrayList<>();
        final Matcher matcher = ARTICLE.matcher(html);
        while (matcher.find()) {
            final String attrs = matcher.group(1);
            final String body = matcher.group(2);
            final String rawHref = Html.first(body, "href=\"([^\"]+)\"");
            final String href = absolute(rawHref);
            if (href == null || (!href.contains("/movie/") && !href.contains("/series/"))) {
                continue;
            }
            final String imageTag = Html.first(body, "(<img[^>]*>)");
            String title = imageTag == null ? null : Html.attr(imageTag, "alt");
            if (Text.empty(title)) {
                title = Html.first(body, "<h3[^>]*>(.*?)</h3>");
            }
            title = Text.clean(Html.text(title));
            if (title.isEmpty()) {
                continue;
            }
            String poster = imageTag == null ? null : Html.attr(imageTag, "src");
            poster = absolute(poster);
            final String year = Html.first(body, "ftv-poster-badge--year[^>]*>(.*?)</span>");
            final boolean series = attrs.contains("--series") || href.contains("/series/");
            cards.add(new Card(href, title, poster, Text.clean(Html.text(year)), series));
        }
        return cards;
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) throws Exception {
        final String stored = Urls.https(mediaId);
        if (stored == null) {
            throw new IllegalArgumentException("رابط عنصر 5TV غير صالح.");
        }
        final Response response = fetchPage(downloader, stored);
        final String html = checked(response.responseBody());
        final String finalPage = Http.finalUrl(response, stored);

        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();
        final String heading = title(html);
        details.title = Text.empty(titleHint) ? heading : titleHint;
        details.poster = poster(html);
        details.description = description(html);

        final Set<String> embeds = new LinkedHashSet<>();
        final Matcher servers = SERVER_URL.matcher(html);
        while (servers.find()) {
            final String url = Urls.https(Html.decode(servers.group(1)));
            if (url != null && Resolvers.supported(url)) {
                embeds.add(url);
            }
        }
        final Matcher iframes = IFRAME.matcher(html);
        while (iframes.find()) {
            final String url = Urls.https(Html.decode(iframes.group(1)));
            if (url != null && Resolvers.supported(url) && seenEmbed(embeds, url)) {
                embeds.add(url);
            }
        }
        if (embeds.isEmpty()) {
            throw new IllegalStateException(
                    "لا توجد سيرفرات مشاهدة مدعومة لهذا العنصر على 5TV حاليًا.");
        }

        final List<ResolvedStream> resolved = Resolvers.resolve(downloader,
                new ArrayList<>(embeds), Math.max(8, embeds.size()),
                Http.origin(finalPage) + "/");
        int index = 0;
        for (final ResolvedStream stream : resolved) {
            if (stream == null || stream.url == null) {
                continue;
            }
            if (HlsExposure.looksLikeHls(stream.url)) {
                if (!HlsExposure.expose(downloader, stream.url, stream.headers,
                        stream.server, details) && Text.empty(details.hlsUrl)) {
                    details.hlsUrl = stream.url;
                    details.manifestHeaders = stream.headers;
                }
                continue;
            }
            final String quality = Text.empty(stream.quality) ? "Auto" : stream.quality;
            final VideoStream video = MediaDetails.video("5tv" + index++, stream.url,
                    quality, stream.headers, stream.server);
            if (video != null) {
                details.videoStreams.add(video);
            }
        }
        if (details.videoStreams.isEmpty() && Text.empty(details.hlsUrl)) {
            throw new IllegalStateException(
                    "لم تُرجع سيرفرات 5TV ملفًا قابلًا للتشغيل حاليًا.");
        }
        details.hlsUrl = details.hlsUrl == null ? "" : details.hlsUrl;
        return details;
    }

    private static boolean seenEmbed(final Set<String> embeds, final String url) {
        return !embeds.contains(url);
    }

    @Override
    public SeriesDetails series(final Downloader downloader, final String seriesId,
                                final String titleHint) throws Exception {
        final String stored = Urls.https(seriesId);
        if (stored == null) {
            throw new IllegalArgumentException("رابط المسلسل غير صالح.");
        }
        final Response response = fetchPage(downloader, stored);
        final String html = checked(response.responseBody());
        final String finalPage = Http.finalUrl(response, stored);
        final String episodeBase = Http.origin(finalPage).isEmpty()
                ? activeBase : Http.origin(finalPage);

        final SeriesDetails details = new SeriesDetails();
        details.title = firstNonEmpty(title(html), titleHint);
        if (Wp.dubbed(details.title)) {
            // keep the dubbing qualifier in the playlist title
            details.title = Text.clean(details.title);
        }
        details.poster = poster(html);
        details.description = description(html);
        details.uploader = displayName();

        final Set<String> seen = new LinkedHashSet<>();
        final Matcher cards = EPISODE_CARD.matcher(html);
        addEpisodes(details, cards, html, episodeBase, seen, 1);
        if (details.episodes.isEmpty()) {
            final Matcher alt = EPISODE_CARD_HREF_FIRST.matcher(html);
            addEpisodes(details, alt, html, episodeBase, seen, 2);
        }
        Collections.sort(details.episodes, new Comparator<EpisodeRef>() {
            @Override
            public int compare(final EpisodeRef a, final EpisodeRef b) {
                if (a.season != b.season) {
                    return Integer.compare(a.season, b.season);
                }
                return Integer.compare(a.episode, b.episode);
            }
        });
        if (details.episodes.isEmpty()) {
            throw new IllegalStateException("لم يُعثر على حلقات لهذا المسلسل على 5TV.");
        }
        return details;
    }

    private void addEpisodes(final SeriesDetails details, final Matcher matcher,
                             final String html, final String episodeBase,
                             final Set<String> seen, final int group) {
        int fallback = 1;
        while (matcher.find()) {
            final String rawHref = matcher.group(1);
            final String inner = matcher.group(2);
            final String path = Urls.relative(rawHref);
            final String url = path == null ? null
                    : (path.startsWith("http") ? Urls.https(path)
                    : (episodeBase.isEmpty() ? null : episodeBase + path));
            if (url == null || !seen.add(url)) {
                continue;
            }
            final int season = seasonAt(html, matcher.start());
            int number = 0;
            final Matcher epNum = EP_NUMBER.matcher(Html.text(inner));
            if (epNum.find()) {
                number = number(epNum.group(1));
            }
            if (number <= 0) {
                final Matcher tail = URL_TAIL_NUMBER.matcher(
                        Urls.pathOf(url).replaceAll("/+$", ""));
                if (tail.find()) {
                    number = number(tail.group(1));
                }
            }
            if (number <= 0) {
                number = fallback;
            }
            fallback = number + 1;
            details.episodes.add(new EpisodeRef(url, episodeBase,
                    "الحلقة " + number, details.poster, season, number, 0));
        }
    }

    private static int seasonAt(final String html, final int position) {
        int season = 1;
        final Matcher matcher = SEASON_PANEL.matcher(html);
        while (matcher.find()) {
            if (matcher.start() > position) {
                break;
            }
            final int value = number(matcher.group(1));
            if (value > 0) {
                season = value;
            }
        }
        return season;
    }

    private String title(final String html) {
        String value = Html.text(Html.first(html, "<h1[^>]*>(.*?)</h1>"));
        if (value.isEmpty()) {
            value = Html.text(Html.first(html, "<title[^>]*>(.*?)</title>"));
            final int dash = value.indexOf(" | ");
            if (dash > 0) {
                value = value.substring(0, dash).trim();
            }
        }
        return value;
    }

    private String poster(final String html) {
        return Urls.resolve(baseUrl + "/",
                Html.first(html, "<meta[^>]*property=\"og:image\"[^>]*content=\"([^\"]+)\""));
    }

    private String description(final String html) {
        return Html.text(Html.first(html,
                "<meta[^>]*name=\"description\"[^>]*content=\"([^\"]*)\""));
    }

    private String absolute(final String raw) {
        if (raw == null) {
            return null;
        }
        String value = Html.decode(raw).trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.startsWith("http://") || value.startsWith("https://")) {
            final String relative = Urls.relative(value);
            final String origin = Http.origin(activeBase);
            if (relative != null && !origin.isEmpty() && value.contains("5ivtv.in")) {
                return Urls.https(origin + relative);
            }
            return Urls.https(value);
        }
        final String origin = Http.origin(activeBase);
        if (value.startsWith("/") && !origin.isEmpty()) {
            return Urls.https(origin + value);
        }
        if (origin.isEmpty()) {
            return null;
        }
        return Urls.resolve(origin + "/", value);
    }

    private static String seriesDisplayTitle(final String raw) {
        String value = Text.clean(Html.text(raw));
        value = value.replaceFirst("^(?:مسلسل|مشاهدة)\\s+", "");
        return value;
    }

    private static String seriesKey(final String title) {
        return seriesDisplayTitle(title).toLowerCase(Locale.ROOT) + Wp.flavorKey(title);
    }

    private static String movieKey(final String title) {
        String value = Text.clean(Html.text(title)).toLowerCase(Locale.ROOT);
        value = value.replaceFirst("^فيلم\\s+", "");
        return value;
    }

    private static String checked(final String html) throws Exception {
        if (html == null || html.trim().isEmpty()
                || html.toLowerCase(Locale.ROOT).contains("just a moment")) {
            throw new IllegalStateException("تعذّر قراءة صفحة 5TV حاليًا.");
        }
        return html;
    }

    private static String firstNonEmpty(final String... values) {
        for (final String value : values) {
            if (!Text.empty(value)) {
                return value.trim();
            }
        }
        return "";
    }

    private static int number(final String value) {
        try {
            return Integer.parseInt(value == null ? "" : value.trim());
        } catch (final Exception e) {
            return 0;
        }
    }

    private static final class Card {
        final String url;
        final String title;
        final String poster;
        final String year;
        final boolean series;

        Card(final String url, final String title, final String poster,
             final String year, final boolean series) {
            this.url = url;
            this.title = title;
            this.poster = poster;
            this.year = year;
            this.series = series;
        }

        boolean dubbed() {
            final String value = (title + " " + url).toLowerCase(Locale.ROOT);
            return value.contains("مدبلج") || value.contains("dubbed");
        }

        boolean matches(final String query) {
            final String normalized = query.toLowerCase(Locale.ROOT).trim();
            if (normalized.isEmpty()) {
                return true;
            }
            final String haystack = (title + " " + Urls.decode(url)).toLowerCase(Locale.ROOT);
            for (final String token : normalized.split("\\s+")) {
                if (token.length() > 1 && !haystack.contains(token)) {
                    return false;
                }
            }
            return true;
        }
    }
}
