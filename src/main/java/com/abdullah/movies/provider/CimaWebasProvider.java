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

import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.util.ArrayList;
import java.util.Collections;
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
 * CimaWebas / سيما وبس (cimawebas.com), a NovaCinemaPlus WordPress site.
 *
 * <p>Search results are plain HTML cards: term cards point at a series page, post cards
 * are either a movie or an episode of a series. Series pages link their season pages and
 * those pages carry one card per episode. Playback uses the {@code data-ncp-watch-server}
 * buttons; the known file hosts are resolved by {@link Resolvers} into direct files or HLS
 * masters.</p>
 */
public final class CimaWebasProvider implements Provider {

    public static final String ID = "cimawebas";
    public static final String DEFAULT_BASE = "https://cimawebas.com";

    private static final Pattern ARTICLE = Pattern.compile(
            "<article[^>]*class=\"([^\"]*)\"[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern CARD_LINK = Pattern.compile(
            "<a[^>]*class=\"[^\"]*ncp-card-link[^\"]*\"[^>]*href=\"([^\"]+)\"",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern ANCHOR = Pattern.compile(
            "<a[^>]*href=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CARD_TITLE_ATTR = Pattern.compile(
            "<span[^>]*class=\"[^\"]*ncp-card-title[^\"]*\"[^>]*title=\"([^\"]*)\"",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CARD_TITLE_TEXT = Pattern.compile(
            "<span[^>]*class=\"[^\"]*ncp-card-title[^\"]*\"[^>]*>(.*?)</span>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern EPISODE_BADGE = Pattern.compile(
            "<span[^>]*class=\"[^\"]*ncp-episode-badge[^\"]*\"[^>]*>(.*?)</span>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SEASON_META = Pattern.compile(
            "<span[^>]*class=\"[^\"]*is-season(?:-number)?[^\"]*\"[^>]*>(.*?)</span>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern YEAR_META = Pattern.compile(
            "<span[^>]*class=\"[^\"]*is-year[^\"]*\"[^>]*>(.*?)</span>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern WATCH_SERVER = Pattern.compile(
            "data-ncp-watch-server=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern IFRAME = Pattern.compile(
            "<iframe[^>]*src=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern YEAR = Pattern.compile("\\b(19\\d{2}|20\\d{2})\\b");
    private static final Pattern EPISODE_DIGITS = Pattern.compile(
            "الحلقة\\s*([0-9٠-٩]{1,4})");
    private static final Pattern SEASON_DIGITS = Pattern.compile(
            "الموسم\\s*([0-9٠-٩]{1,2})");
    private static final Pattern SEASON_IN_URL = Pattern.compile(
            "الموسم[-_\\s]+([^/?#\\-_]+(?:[-_\\s]+(?:عشر|عشرة))?)");
    private static final Pattern QUICK_LIST = Pattern.compile(
            "ncp-quick-episodes-list\"[^>]*>(.*?)</div>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final Map<String, Integer> SEASON_WORDS = new LinkedHashMap<>();

    static {
        SEASON_WORDS.put("الاول", 1);
        SEASON_WORDS.put("الأول", 1);
        SEASON_WORDS.put("الاولي", 1);
        SEASON_WORDS.put("الأولى", 1);
        SEASON_WORDS.put("الثاني", 2);
        SEASON_WORDS.put("الثانية", 2);
        SEASON_WORDS.put("الثالث", 3);
        SEASON_WORDS.put("الثالثة", 3);
        SEASON_WORDS.put("الرابع", 4);
        SEASON_WORDS.put("الرابعة", 4);
        SEASON_WORDS.put("الخامس", 5);
        SEASON_WORDS.put("الخامسة", 5);
        SEASON_WORDS.put("السادس", 6);
        SEASON_WORDS.put("السادسة", 6);
        SEASON_WORDS.put("السابع", 7);
        SEASON_WORDS.put("السابعة", 7);
        SEASON_WORDS.put("الثامن", 8);
        SEASON_WORDS.put("الثامنة", 8);
        SEASON_WORDS.put("التاسع", 9);
        SEASON_WORDS.put("التاسعة", 9);
        SEASON_WORDS.put("العاشر", 10);
        SEASON_WORDS.put("العاشرة", 10);
        SEASON_WORDS.put("الحادي عشر", 11);
        SEASON_WORDS.put("الحادية عشر", 11);
        SEASON_WORDS.put("الثاني عشر", 12);
        SEASON_WORDS.put("الثانية عشر", 12);
        SEASON_WORDS.put("الثالث عشر", 13);
        SEASON_WORDS.put("الرابع عشر", 14);
        SEASON_WORDS.put("الخامس عشر", 15);
        SEASON_WORDS.put("السادس عشر", 16);
        SEASON_WORDS.put("السابع عشر", 17);
        SEASON_WORDS.put("الثامن عشر", 18);
        SEASON_WORDS.put("التاسع عشر", 19);
        SEASON_WORDS.put("العشرون", 20);
    }

    private final String baseUrl;

    public CimaWebasProvider(final String baseUrl) {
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
        return "CimaWebas";
    }

    private Map<String, String> headers(final String referer) {
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept-Language", "ar,en;q=0.8");
        headers.put("Accept",
                "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        headers.put("Referer", Text.empty(referer) ? baseUrl + "/" : referer);
        return headers;
    }

    @Override
    public List<MediaItem> search(final Downloader downloader, final String rawQuery)
            throws Exception {
        final String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) {
            return Collections.emptyList();
        }
        final String url = baseUrl + "/search/"
                + Urls.encode(query).replace("+", "%20") + "/";
        final Response response = Http.get(downloader, url, headers(null));
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new IllegalStateException("تعذّر البحث في CimaWebas (HTTP "
                    + response.responseCode() + ").");
        }
        final String html = response.responseBody();
        if (html == null || html.trim().isEmpty()) {
            throw new IllegalStateException("لم يُرجع CimaWebas أي نتائج بحث.");
        }

        final Map<String, MediaItem> items = new LinkedHashMap<>();
        final Matcher article = ARTICLE.matcher(html);
        while (article.find()) {
            final String classes = article.group(1).toLowerCase(Locale.ROOT);
            final int start = article.start();
            final int end = html.indexOf("</article>", article.end());
            if (end < 0) {
                continue;
            }
            final String card = html.substring(start, end + 10);
            String href = Html.first(card, CARD_LINK.pattern());
            if (href == null) {
                href = Html.first(card, ANCHOR.pattern());
            }
            final String link = Urls.resolve(baseUrl + "/", Html.decode(href));
            if (link == null) {
                continue;
            }
            final String decoded = Urls.decode(link);
            final String rawTitle = cardTitle(card);
            if (Text.empty(rawTitle)) {
                continue;
            }

            if (classes.contains("ncp-assembly-card")) {
                // A manually collected "film series" page; it is not a single title.
                continue;
            }
            if (classes.contains("ncp-term-card")) {
                // Skip season-specific term pages; the main series page lists every season.
                if (decoded.contains("الموسم") || !decoded.contains("/series/")) {
                    continue;
                }
                final String title = Wp.showTitle(rawTitle);
                if (title.isEmpty() || !matches(query, rawTitle, title)) {
                    continue;
                }
                final String poster = poster(card);
                final String year = year(card, rawTitle);
                items.putIfAbsent(link, new MediaItem(ID, link, title, poster, year,
                        MediaItem.SERIES, null));
                continue;
            }
            if (!classes.contains("post-")) {
                continue;
            }
            final boolean episode = card.contains("ncp-episode-badge")
                    || decoded.contains("الحلقة") || classes.contains("series--");
            if (episode) {
                continue;
            }
            final String title = Wp.movieTitle(rawTitle);
            if (title.isEmpty() || !matches(query, rawTitle, title)) {
                continue;
            }
            final String poster = poster(card);
            final String year = year(card, rawTitle);
            items.putIfAbsent(link, new MediaItem(ID, link, title, poster, year,
                    MediaItem.MOVIE, null));
        }
        return new ArrayList<>(items.values());
    }

    private static boolean matches(final String query, final String rawTitle,
                                   final String cleanTitle) {
        return Wp.matches(query, rawTitle) || Wp.matches(query, cleanTitle);
    }

    private static String cardTitle(final String card) {
        String raw = Html.first(card, CARD_TITLE_ATTR.pattern());
        if (Text.empty(raw)) {
            raw = Html.first(card, CARD_TITLE_TEXT.pattern());
        }
        if (!Text.empty(raw)) {
            final String text = Html.text(raw);
            if (!text.isEmpty()) {
                return text;
            }
        }
        final String alt = Html.first(card,
                "<img[^>]*alt=\"([^\"]+)\"");
        return Text.empty(alt) ? "" : Html.text(alt);
    }

    /** Picks the real poster, ignoring the inline lazy-load placeholder image. */
    private String poster(final String card) {
        for (final String pattern : new String[]{
                "data-src=\"([^\"]+)\"", "data-lazy-src=\"([^\"]+)\"",
                "src=\"([^\"]+)\""}) {
            final Matcher matcher = Pattern.compile(pattern,
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(card);
            while (matcher.find()) {
                final String raw = Html.decode(matcher.group(1));
                if (raw == null || raw.startsWith("data:") || raw.contains("placeholder")) {
                    continue;
                }
                final String url = Urls.resolve(baseUrl + "/", raw);
                if (url == null) {
                    continue;
                }
                if (url.contains("poster-placeholder")) {
                    continue;
                }
                return url;
            }
        }
        return null;
    }

    private static String year(final String card, final String rawTitle) {
        // The card meta on term/series cards can be the year the page was added, so an
        // explicit release year in the title always wins.
        final Matcher titleYear = YEAR.matcher(rawTitle == null ? "" : rawTitle);
        if (titleYear.find()) {
            return titleYear.group(1);
        }
        final String meta = Html.first(card, YEAR_META.pattern());
        if (!Text.empty(meta)) {
            final Matcher m = YEAR.matcher(Html.text(meta));
            if (m.find()) {
                return m.group(1);
            }
        }
        return null;
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) throws Exception {
        final String pageUrl = Urls.https(mediaId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط عنصر CimaWebas غير صالح.");
        }
        final String decodedPath = Urls.decode(pageUrl);
        final String watchUrl = decodedPath.contains("/watch/") ? pageUrl
                : Wp.watchUrl(pageUrl);
        final Response response = Http.get(downloader, watchUrl, headers(null));
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new IllegalStateException("تعذّر فتح صفحة المشاهدة على CimaWebas (HTTP "
                    + response.responseCode() + ").");
        }
        final String html = response.responseBody();
        if (html == null || html.trim().isEmpty()) {
            throw new IllegalStateException("صفحة المشاهدة على CimaWebas فارغة.");
        }
        final String finalUrl = Http.finalUrl(response, watchUrl);

        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();
        final String h1 = Wp.h1(html);
        String fallbackTitle = Text.empty(h1) ? Wp.titleTag(html) : Wp.movieTitle(h1);
        if (Text.empty(fallbackTitle)) {
            fallbackTitle = Wp.titleTag(html);
        }
        details.title = Text.empty(titleHint) ? Text.clean(fallbackTitle)
                : Html.text(titleHint);
        details.poster = Wp.ogImage(html);
        final String description = Wp.description(html);
        details.description = description.length() > 500
                ? description.substring(0, 500).trim() : description;

        final Set<String> embeds = new LinkedHashSet<>();
        final Matcher server = WATCH_SERVER.matcher(html);
        while (server.find()) {
            final String embed = Urls.resolve(baseUrl + "/",
                    Html.decode(server.group(1)));
            if (embed != null && Resolvers.supported(embed)) {
                embeds.add(embed);
            }
        }
        final Matcher iframe = IFRAME.matcher(html);
        while (iframe.find()) {
            final String embed = Urls.resolve(finalUrl, Html.decode(iframe.group(1)));
            if (embed != null && Resolvers.supported(embed)) {
                embeds.add(embed);
            }
        }
        if (embeds.isEmpty()) {
            throw new IllegalStateException(
                    "لا يوجد سيرفر مدعوم لهذا العنصر على CimaWebas حاليًا.");
        }

        final String referer = Http.origin(finalUrl) + "/";
        final List<ResolvedStream> resolved = Resolvers.resolve(downloader, new ArrayList<>(embeds),
                8, referer);
        final List<ResolvedStream> hlsStreams = new ArrayList<>();
        for (final ResolvedStream stream : resolved) {
            if (stream == null || stream.url == null) {
                continue;
            }
            if (HlsExposure.looksLikeHls(stream.url)) {
                hlsStreams.add(stream);
                continue;
            }
            final String quality = Text.empty(stream.quality) ? "Auto" : stream.quality;
            final String label = Text.empty(stream.server)
                    ? quality : quality + " · " + stream.server;
            final VideoStream video = MediaDetails.video(
                    "cw" + details.videoStreams.size(), stream.url, label,
                    stream.headers, stream.server);
            if (video != null) {
                details.videoStreams.add(video);
            }
        }
        if (hlsStreams.size() == 1) {
            final ResolvedStream stream = hlsStreams.get(0);
            if (!HlsExposure.expose(downloader, stream.url, stream.headers,
                    stream.server, details) && Text.empty(details.hlsUrl)) {
                details.hlsUrl = stream.url;
                details.manifestHeaders = stream.headers;
            }
        } else if (hlsStreams.size() > 1) {
            final List<Future<MediaDetails>> futures = new ArrayList<>();
            for (final ResolvedStream stream : hlsStreams) {
                futures.add(Parallel.submit(() -> {
                    final MediaDetails part = new MediaDetails();
                    if (!HlsExposure.expose(downloader, stream.url, stream.headers,
                            stream.server, part)) {
                        part.videoStreams.clear();
                    }
                    return part;
                }));
            }
            for (int i = 0; i < hlsStreams.size(); i++) {
                final ResolvedStream stream = hlsStreams.get(i);
                final MediaDetails part = Parallel.getQuietly(futures.get(i), 12000, null);
                if (part == null || part.videoStreams.isEmpty()) {
                    if (Text.empty(details.hlsUrl)) {
                        details.hlsUrl = stream.url;
                        details.manifestHeaders = stream.headers;
                    }
                    continue;
                }
                details.videoStreams.addAll(part.videoStreams);
                details.audioStreams.addAll(part.audioStreams);
                details.subtitles.addAll(part.subtitles);
            }
        }
        if (details.videoStreams.isEmpty() && Text.empty(details.hlsUrl)) {
            throw new IllegalStateException(
                    "لم تُرجع سيرفرات CimaWebas ملفًا قابلًا للتشغيل حاليًا.");
        }
        if (details.hlsUrl == null) {
            details.hlsUrl = "";
        }
        return details;
    }

    @Override
    public SeriesDetails series(final Downloader downloader, final String seriesId,
                                final String titleHint) throws Exception {
        final String pageUrl = Urls.https(seriesId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط مسلسل CimaWebas غير صالح.");
        }
        final Response response = Http.get(downloader, pageUrl, headers(null));
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new IllegalStateException("تعذّر فتح صفحة المسلسل على CimaWebas (HTTP "
                    + response.responseCode() + ").");
        }
        final String html = response.responseBody();
        if (html == null || html.trim().isEmpty()) {
            throw new IllegalStateException("صفحة المسلسل على CimaWebas فارغة.");
        }
        final String finalPage = Http.finalUrl(response, pageUrl);
        final SeriesDetails details = new SeriesDetails();
        details.uploader = displayName();
        String heading = Wp.showTitle(Wp.h1(html));
        if (Text.empty(heading)) {
            heading = Wp.showTitle(Wp.titleTag(html));
        }
        details.title = Text.empty(titleHint) ? heading : Html.text(titleHint);
        if (Text.empty(details.title)) {
            details.title = "مسلسل";
        }
        details.poster = Wp.ogImage(html);
        if (Text.empty(details.poster) || details.poster.contains("site-icon")
                || details.poster.contains("cropped-")) {
            final Matcher firstCard = ARTICLE.matcher(html);
            if (firstCard.find()) {
                final int end = html.indexOf("</article>", firstCard.end());
                if (end > 0) {
                    final String cardPoster = poster(html.substring(firstCard.start(),
                            end + 10));
                    if (!Text.empty(cardPoster)) {
                        details.poster = cardPoster;
                    }
                }
            }
        }
        String description = Wp.description(html);
        if (Text.empty(description)) {
            final Matcher story = Pattern.compile(
                    "ncp-series-story.*?<p[^>]*>(.*?)</p>",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(html);
            if (story.find()) {
                description = Html.text(story.group(1));
            }
        }
        details.description = description.length() > 500
                ? description.substring(0, 500).trim() : description;

        // Every season has its own /series/...-الموسم-N/ page.
        final Set<String> seasonLinks = new LinkedHashSet<>();
        final Matcher anchors = ANCHOR.matcher(html);
        while (anchors.find()) {
            final String link = Urls.resolve(baseUrl + "/",
                    Html.decode(anchors.group(1)));
            if (link == null) {
                continue;
            }
            final String decoded = Urls.decode(link);
            if (decoded.contains("/series/") && decoded.contains("الموسم")
                    && !decoded.contains("/feed/") && !samePage(link, finalPage)) {
                seasonLinks.add(link);
            }
        }

        final Set<String> seen = new LinkedHashSet<>();
        final int baseSeason = seasonNumber(Urls.decode(finalPage));
        // Some series pages render their episodes directly (single-season shows).
        parseEpisodesInto(details, html, finalPage, baseSeason, details.poster, seen, true);

        List<String> seasons = new ArrayList<>(seasonLinks);
        if (seasons.size() > 30) {
            seasons = seasons.subList(0, 30);
        }
        final List<Future<List<EpisodeRef>>> futures = new ArrayList<>();
        for (final String seasonUrl : seasons) {
            futures.add(Parallel.submit(() -> {
                final Response seasonResponse = Http.get(downloader, seasonUrl,
                        headers(null));
                if (seasonResponse.responseCode() < 200
                        || seasonResponse.responseCode() >= 300) {
                    return Collections.<EpisodeRef>emptyList();
                }
                final String seasonHtml = seasonResponse.responseBody();
                if (seasonHtml == null || seasonHtml.trim().isEmpty()) {
                    return Collections.<EpisodeRef>emptyList();
                }
                final List<EpisodeRef> list = new ArrayList<>();
                final Set<String> localSeen = new LinkedHashSet<>();
                final SeriesDetails temp = new SeriesDetails();
                temp.episodes.addAll(list);
                parseEpisodesInto(temp, seasonHtml,
                        Http.finalUrl(seasonResponse, seasonUrl),
                        seasonNumber(Urls.decode(seasonUrl)), details.poster,
                        localSeen, false);
                return temp.episodes;
            }));
        }
        for (final Future<List<EpisodeRef>> future : futures) {
            final List<EpisodeRef> list = Parallel.getQuietly(future, 20000,
                    Collections.<EpisodeRef>emptyList());
            for (final EpisodeRef ep : list) {
                final String key = ep.season + "|" + ep.episode;
                if (seen.add(key)) {
                    details.episodes.add(ep);
                }
            }
        }

        Collections.sort(details.episodes, (a, b) -> {
            if (a.season != b.season) {
                return Integer.compare(a.season, b.season);
            }
            return Integer.compare(a.episode, b.episode);
        });
        if (details.episodes.isEmpty()) {
            throw new IllegalStateException(
                    "لم يتم العثور على حلقات لهذا المسلسل على CimaWebas.");
        }
        return details;
    }

    private static boolean samePage(final String a, final String b) {
        return stripSlash(a).equalsIgnoreCase(stripSlash(b));
    }

    private static String stripSlash(final String value) {
        if (value == null) {
            return "";
        }
        String out = value.trim();
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    /**
     * Reads episode cards from one series or season page into {@code details}. Only cards
     * with an episode badge (or an episode-style URL) are used.
     */
    private void parseEpisodesInto(final SeriesDetails details, final String html,
                                          final String pageUrl, final int fallbackSeason,
                                          final String defaultPoster,
                                          final Set<String> seen,
                                          final boolean includeQuickLinks) {
        final int pageSeason = fallbackSeason > 0 ? fallbackSeason
                : seasonNumber(Urls.decode(pageUrl));
        final Matcher article = ARTICLE.matcher(html);
        int index = 0;
        while (article.find()) {
            final String classes = article.group(1).toLowerCase(Locale.ROOT);
            if (!classes.contains("post-")) {
                continue;
            }
            final int end = html.indexOf("</article>", article.end());
            if (end < 0) {
                break;
            }
            final String card = html.substring(article.start(), end + 10);
            final String badge = Html.first(card, EPISODE_BADGE.pattern());
            final String hrefRaw = Html.first(card, CARD_LINK.pattern()) != null
                    ? Html.first(card, CARD_LINK.pattern())
                    : Html.first(card, ANCHOR.pattern());
            final String link = Urls.resolve(pageUrl, Html.decode(hrefRaw));
            if (link == null) {
                continue;
            }
            final String decoded = Urls.decode(link);
            if (Text.empty(badge) && !decoded.contains("الحلقة")) {
                continue;
            }
            index++;
            final int episodeNumber = episodeNumber(badge, decoded, index);
            if (episodeNumber <= 0) {
                continue;
            }
            final String seasonText = Html.first(card, SEASON_META.pattern());
            int season = seasonNumber(seasonText);
            if (season <= 0) {
                season = seasonNumber(decoded);
            }
            if (season <= 0) {
                season = pageSeason > 0 ? pageSeason : 1;
            }
            final String key = season + "|" + episodeNumber;
            if (!seen.add(key)) {
                continue;
            }
            final String poster = poster(card);
            final String title = "الحلقة " + episodeNumber;
            details.episodes.add(new EpisodeRef(link, pageUrl, title,
                    Text.empty(poster) ? defaultPoster : poster, season, episodeNumber, 0));
        }

        if (includeQuickLinks && details.episodes.isEmpty()) {
            final Matcher quick = QUICK_LIST.matcher(html);
            int quickIndex = 0;
            while (quick.find()) {
                final Matcher links = ANCHOR.matcher(quick.group(1));
                while (links.find()) {
                    final String link = Urls.resolve(pageUrl,
                            Html.decode(links.group(1)));
                    if (link == null) {
                        continue;
                    }
                    final String decoded = Urls.decode(link);
                    if (!decoded.contains("الحلقة") && !decoded.contains("watch")) {
                        continue;
                    }
                    quickIndex++;
                    final int ep = episodeNumber("", decoded, quickIndex);
                    int season = seasonNumber(decoded);
                    if (season <= 0) {
                        season = pageSeason > 0 ? pageSeason : 1;
                    }
                    final String key = season + "|" + ep;
                    if (ep <= 0 || !seen.add(key)) {
                        continue;
                    }
                    details.episodes.add(new EpisodeRef(link, pageUrl, "الحلقة " + ep,
                            defaultPoster, season, ep, 0));
                }
            }
        }
    }

    private static int episodeNumber(final String badge, final String decodedUrl,
                                     final int fallback) {
        int value = digitsAfterArabic(badge, EPISODE_DIGITS);
        if (value <= 0) {
            value = digitsAfterArabic(decodedUrl, EPISODE_DIGITS);
        }
        if (value <= 0) {
            final Matcher url = Pattern.compile("الحلقة[-_\\s]*(\\d{1,4})")
                    .matcher(decodedUrl);
            if (url.find()) {
                value = parseInt(url.group(1));
            }
        }
        return value > 0 ? value : fallback;
    }

    private static int digitsAfterArabic(final String value, final Pattern pattern) {
        if (value == null) {
            return 0;
        }
        final Matcher matcher = pattern.matcher(Html.text(value));
        return matcher.find() ? parseInt(matcher.group(1)) : 0;
    }

    private static int seasonNumber(final String value) {
        if (value == null) {
            return 0;
        }
        final String text = Html.text(value);
        final Matcher digits = SEASON_DIGITS.matcher(text);
        if (digits.find()) {
            return parseInt(digits.group(1));
        }
        for (final Map.Entry<String, Integer> entry : SEASON_WORDS.entrySet()) {
            if (text.contains("الموسم " + entry.getKey())
                    || text.contains("الموسم-" + entry.getKey())
                    || text.contains("الموسم_" + entry.getKey())) {
                return entry.getValue();
            }
        }
        // Walk words longest-first so "الثاني عشر" wins over "الثاني".
        final Matcher url = SEASON_IN_URL.matcher(text);
        if (url.find()) {
            final String token = url.group(1).trim();
            for (final Map.Entry<String, Integer> entry : SEASON_WORDS.entrySet()) {
                if (token.equals(entry.getKey()) || token.startsWith(entry.getKey())) {
                    return entry.getValue();
                }
            }
            final Matcher number = Pattern.compile("[0-9٠-٩]+").matcher(token);
            if (number.find()) {
                return parseInt(number.group());
            }
        }
        return 0;
    }

    private static int parseInt(final String raw) {
        if (raw == null) {
            return 0;
        }
        final StringBuilder digits = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            final char c = raw.charAt(i);
            if (c >= '0' && c <= '9') {
                digits.append(c);
            } else if (c >= '\u0660' && c <= '\u0669') {
                digits.append((char) ('0' + (c - '\u0660')));
            } else if (c >= '\u06F0' && c <= '\u06F9') {
                digits.append((char) ('0' + (c - '\u06F0')));
            }
        }
        if (digits.length() == 0) {
            return 0;
        }
        try {
            return Integer.parseInt(digits.toString());
        } catch (final Exception e) {
            return 0;
        }
    }
}
