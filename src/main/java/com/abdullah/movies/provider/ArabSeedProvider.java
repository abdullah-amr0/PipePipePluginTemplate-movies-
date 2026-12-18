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
import com.abdullah.movies.util.Titles;
import com.abdullah.movies.util.Urls;
import com.abdullah.movies.util.Wp;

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
 * ArabSeed / عرب سيد (arabsed.live): Arabic movies, series and programs.
 *
 * <p>Search uses the WordPress REST API. Series episodes are shown in search as posts;
 * each show is grouped and resolved to its {@code /series/.../} playlist page, which lists
 * every season and its episodes. Playback embeds (Doodstream, Mixdrop, 1vid, Vidmoly,
 * Voe, VidSpeed ...) are resolved by {@link Resolvers}.</p>
 */
public final class ArabSeedProvider implements Provider {

    public static final String ID = "arabsed";
    public static final String DEFAULT_BASE = "https://arabsed.live";

    private static final Pattern YEAR = Pattern.compile("\\b(19\\d{2}|20[0-3]\\d)\\b");
    private static final Pattern SERIES_LINK = Pattern.compile(
            "href=[\"'](https?://[^\"'/]+/series/[^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EPISODE_LINK = Pattern.compile(
            "href=[\"'](https?://[^\"']*arabepisode[^\"']*)[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EPISODES_LIST = Pattern.compile(
            "<ul[^>]*class=[\"'][^\"']*episodes__list[^\"']*[\"'][^>]*>(.*?)</ul>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern ANCHOR_BLOCK = Pattern.compile(
            "<a[^>]*href=[\"']([^\"']+)[\"'][^>]*>(.*?)</a>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern EPI_NUM = Pattern.compile(
            "epi__num[^>]*>.*?<b>\\s*([0-9٠-٩]+)\\s*</b>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SEASONS_BLOCK = Pattern.compile(
            "id=[\"']seasons__list[\"'][^>]*>(.*?)</div>\\s*</div>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern WATCH_SERVER = Pattern.compile(
            "data-src=[\"'](https?://[^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern IFRAME = Pattern.compile(
            "<iframe[^>]*src=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern URL_EPISODE = Pattern.compile("[-_]e(\\d{1,4})/?$");
    private static final Pattern TITLE_EPISODE = Pattern.compile("الحلقة\\s*([0-9٠-٩]+)");
    private static final Pattern TITLE_SEASON = Pattern.compile(
            "الموسم\\s+(الاول|الأول|الثاني|الثالث|الرابع|الخامس|السادس|السابع|الثامن"
                    + "|التاسع|العاشر|الحادي عشر|الثاني عشر|الثالث عشر|الرابع عشر"
                    + "|الخامس عشر|السادس عشر|السابع عشر|الثامن عشر|التاسع عشر|العشرون"
                    + "|[0-9٠-٩]{1,2})");

    private static final Map<String, Integer> SEASON_WORDS = new LinkedHashMap<>();

    static {
        SEASON_WORDS.put("الاول", 1);
        SEASON_WORDS.put("الأول", 1);
        SEASON_WORDS.put("الثاني", 2);
        SEASON_WORDS.put("الثالث", 3);
        SEASON_WORDS.put("الرابع", 4);
        SEASON_WORDS.put("الخامس", 5);
        SEASON_WORDS.put("السادس", 6);
        SEASON_WORDS.put("السابع", 7);
        SEASON_WORDS.put("الثامن", 8);
        SEASON_WORDS.put("التاسع", 9);
        SEASON_WORDS.put("العاشر", 10);
        SEASON_WORDS.put("الحادي عشر", 11);
        SEASON_WORDS.put("الثاني عشر", 12);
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

    public ArabSeedProvider(final String baseUrl) {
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
        return "ArabSeed";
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
        final List<Wp.Post> posts = Wp.searchAll(downloader, baseUrl, query, 40, 2);
        if (posts.isEmpty()) {
            return Collections.emptyList();
        }

        final List<MediaItem> items = new ArrayList<>();
        final Set<String> movieLinks = new LinkedHashSet<>();
        final Map<String, ShowGroup> shows = new LinkedHashMap<>();
        for (final Wp.Post post : posts) {
            if (post == null || Text.empty(post.link) || Text.empty(post.title)) {
                continue;
            }
            final String raw = post.title;
            final String decoded = Urls.decode(post.link);
            final boolean episodeByUrl = decoded.contains("arabepisode")
                    || decoded.contains("/episode-");
            final boolean episodeByTitle = raw.contains("الحلقة")
                    && (raw.contains("مسلسل") || raw.contains("برنامج")
                    || raw.contains("انمي") || raw.contains("أنمي")
                    || raw.contains("مسابقة") || raw.contains("عرض"));
            if (episodeByUrl || episodeByTitle) {
                final String show = showTitle(raw);
                if (Text.empty(show)) {
                    continue;
                }
                final String key = Titles.key(show);
                final String groupKey = key.isEmpty()
                        ? show.toLowerCase(Locale.ROOT) : key;
                ShowGroup group = shows.get(groupKey);
                if (group == null) {
                    group = new ShowGroup(show, post.poster, post.link, yearOf(raw));
                    shows.put(groupKey, group);
                }
                if (Text.empty(group.poster) && !Text.empty(post.poster)) {
                    group.poster = post.poster;
                }
                continue;
            }
            final String title = Wp.movieTitle(raw);
            if (Text.empty(title) || !matchesQuery(query, raw, title)) {
                continue;
            }
            if (!movieLinks.add(post.link)) {
                continue;
            }
            items.add(new MediaItem(ID, post.link, title, post.poster, yearOf(raw),
                    MediaItem.MOVIE, null));
        }

        // A show's episodes in search results point to episode pages; the playlist page is
        // linked from each episode page, so resolve one representative per show.
        final List<String> showKeys = new ArrayList<>(shows.keySet());
        final int showCount = Math.min(12, showKeys.size());
        final List<Future<String>> futures = new ArrayList<>();
        for (int i = 0; i < showCount; i++) {
            final ShowGroup group = shows.get(showKeys.get(i));
            futures.add(Parallel.submit(() -> findSeriesLink(downloader, group.repLink)));
        }
        final Set<String> seriesLinks = new LinkedHashSet<>();
        for (int i = 0; i < showCount; i++) {
            final ShowGroup group = shows.get(showKeys.get(i));
            final String seriesLink = Parallel.getQuietly(futures.get(i), 12000, null);
            if (Text.empty(seriesLink) || !seriesLinks.add(seriesLink)) {
                continue;
            }
            if (!matchesQuery(query, group.title, group.title)) {
                continue;
            }
            items.add(new MediaItem(ID, seriesLink, group.title, group.poster, group.year,
                    MediaItem.SERIES, null));
        }
        return items;
    }

    private static String showTitle(final String raw) {
        String title = Wp.showTitle(raw);
        title = title.replaceFirst("^برنامج\\s+", "")
                .replaceFirst("^عرض\\s+", "")
                .replaceFirst("^مسابقة\\s+", "");
        return Text.clean(title);
    }

    private static String yearOf(final String raw) {
        final Matcher matcher = YEAR.matcher(raw == null ? "" : raw);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static boolean matchesQuery(final String query, final String raw,
                                        final String clean) {
        return Wp.matches(query, raw) || Wp.matches(query, clean);
    }

    private String findSeriesLink(final Downloader downloader, final String episodeUrl) {
        try {
            final Response response = Http.get(downloader, episodeUrl, headers(baseUrl + "/"));
            if (response.responseCode() < 200 || response.responseCode() >= 300) {
                return null;
            }
            final String html = response.responseBody();
            if (html == null) {
                return null;
            }
            final String finalUrl = Http.finalUrl(response, episodeUrl);
            final Matcher matcher = SERIES_LINK.matcher(html);
            while (matcher.find()) {
                final String raw = Html.decode(matcher.group(1));
                if (Urls.decode(raw).contains("/feed/")) {
                    continue;
                }
                final String link = Urls.resolve(finalUrl, raw);
                if (link != null && Urls.decode(link).contains("/series/")) {
                    return link;
                }
            }
        } catch (final Exception ignored) {
            // show must have a playlist page to be usable
        }
        return null;
    }

    /** Page poster: og:image, else the first real content image. */
    private String poster(final String html) {
        String poster = Wp.ogImage(html);
        if (!Text.empty(poster) && !poster.contains("cropped-") && !poster.contains("site-icon")) {
            return poster;
        }
        final Matcher img = Pattern.compile(
                "<img[^>]+(?:src|data-src)=[\"']([^\"']+)[\"']",
                Pattern.CASE_INSENSITIVE).matcher(html == null ? "" : html);
        while (img.find()) {
            final String raw = Html.decode(img.group(1));
            if (raw.startsWith("data:") || raw.contains("default-user-image")
                    || raw.contains("/themes/") || raw.contains("logo")) {
                continue;
            }
            final String resolved = Urls.resolve(baseUrl + "/", raw);
            if (resolved != null) {
                return resolved;
            }
        }
        return poster;
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) throws Exception {
        final String pageUrl = Urls.https(mediaId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط عنصر ArabSeed غير صالح.");
        }
        final String watchUrl = Urls.decode(pageUrl).endsWith("/watch/") ? pageUrl
                : (pageUrl.endsWith("/") ? pageUrl + "watch/" : pageUrl + "/watch/");
        final Response response = Http.get(downloader, watchUrl, headers(baseUrl + "/"));
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new IllegalStateException("تعذّر فتح صفحة المشاهدة على ArabSeed (HTTP "
                    + response.responseCode() + ").");
        }
        final String html = response.responseBody();
        if (html == null || html.trim().isEmpty()) {
            throw new IllegalStateException("صفحة المشاهدة على ArabSeed فارغة.");
        }
        final String finalUrl = Http.finalUrl(response, watchUrl);
        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();

        String fallbackTitle = Wp.movieTitle(Wp.h1(html));
        if (Text.empty(fallbackTitle)) {
            fallbackTitle = Wp.movieTitle(Wp.titleTag(html));
        }
        details.title = Text.empty(titleHint) ? Text.clean(fallbackTitle)
                : Html.text(titleHint);
        details.poster = poster(html);
        String description = Wp.description(html);
        if (description.contains("عرب سيد ArabSeed") || description.contains("شاهد وحمّل أحدث")) {
            description = "";
        }
        details.description = description.length() > 500
                ? description.substring(0, 500).trim() : description;

        final Set<String> embeds = new LinkedHashSet<>();
        final Matcher server = WATCH_SERVER.matcher(html);
        while (server.find()) {
            final String embed = Urls.resolve(finalUrl, Html.decode(server.group(1)));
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
                    "لا يوجد سيرفر مدعوم لهذا العنصر على ArabSeed حاليًا.");
        }

        final String referer = Http.origin(finalUrl) + "/";
        final List<ResolvedStream> resolved = Resolvers.resolve(downloader,
                new ArrayList<>(embeds), 10, referer);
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
                    "as" + details.videoStreams.size(), stream.url, label,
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
                    "لم تُرجع سيرفرات ArabSeed ملفًا قابلًا للتشغيل حاليًا.");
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
            throw new IllegalArgumentException("رابط مسلسل ArabSeed غير صالح.");
        }
        final Response response = Http.get(downloader, pageUrl, headers(baseUrl + "/"));
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new IllegalStateException("تعذّر فتح صفحة المسلسل على ArabSeed (HTTP "
                    + response.responseCode() + ").");
        }
        final String html = response.responseBody();
        if (html == null || html.trim().isEmpty()) {
            throw new IllegalStateException("صفحة المسلسل على ArabSeed فارغة.");
        }
        final String finalPage = Http.finalUrl(response, pageUrl);
        final SeriesDetails details = new SeriesDetails();
        details.uploader = displayName();

        String heading = Wp.showTitle(Wp.h1(html));
        if (Text.empty(heading) || heading.contains("الحلقة")) {
            heading = showTitle(Wp.titleTag(html).replaceFirst("\\s*[-–|]\\s*عرب سيد.*$", ""));
        }
        details.title = Text.empty(titleHint) ? heading : Html.text(titleHint);
        if (Text.empty(details.title)) {
            details.title = "مسلسل";
        }
        details.poster = poster(html);
        String description = Wp.description(html);
        if (description.contains("عرب سيد ArabSeed") || description.contains("شاهد وحمّل أحدث")) {
            description = "";
        }
        details.description = description.length() > 500
                ? description.substring(0, 500).trim() : description;

        final Set<String> seasonLinks = new LinkedHashSet<>();
        seasonLinks.add(finalPage);
        final Matcher block = SEASONS_BLOCK.matcher(html);
        while (block.find()) {
            final Matcher anchors = Pattern.compile(
                    "<a[^>]*href=[\"']([^\"']+)[\"']",
                    Pattern.CASE_INSENSITIVE).matcher(block.group(1));
            while (anchors.find()) {
                final String link = Urls.resolve(finalPage, Html.decode(anchors.group(1)));
                final String decoded = Urls.decode(link == null ? "" : link);
                if (link != null && decoded.contains("/series/")
                        && !decoded.contains("/feed/")) {
                    seasonLinks.add(link);
                }
            }
        }
        // Also catch season links outside the dropdown when the theme omits the block.
        final Matcher fallbackLinks = SERIES_LINK.matcher(html);
        while (fallbackLinks.find()) {
            final String raw = Html.decode(fallbackLinks.group(1));
            final String decoded = Urls.decode(raw);
            if (decoded.contains("/feed/") || !decoded.contains("الموسم")) {
                continue;
            }
            final String link = Urls.resolve(finalPage, raw);
            if (link != null) {
                seasonLinks.add(link);
            }
        }

        final Set<String> seen = new LinkedHashSet<>();
        final List<String> seasons = new ArrayList<>(seasonLinks);
        final List<Future<List<EpisodeRef>>> futures = new ArrayList<>();
        for (int i = 0; i < seasons.size(); i++) {
            final String seasonUrl = seasons.get(i);
            final int index = i;
            futures.add(Parallel.submit(() -> {
                try {
                    final Response r = Http.get(downloader, seasonUrl, headers(baseUrl + "/"));
                    if (r.responseCode() < 200 || r.responseCode() >= 300
                            || r.responseBody() == null) {
                        return Collections.<EpisodeRef>emptyList();
                    }
                    final String seasonHtml = r.responseBody();
                    final String finalSeason = Http.finalUrl(r, seasonUrl);
                    int season = seasonNumber(Urls.decode(finalSeason));
                    if (season <= 0) {
                        season = seasonNumber(Html.text(seasonHtml));
                    }
                    if (season <= 0) {
                        season = index + 1;
                    }
                    return episodes(seasonHtml, finalSeason, seriesId, season,
                            details.poster);
                } catch (final Exception e) {
                    return Collections.<EpisodeRef>emptyList();
                }
            }));
        }
        for (final Future<List<EpisodeRef>> future : futures) {
            final List<EpisodeRef> list = Parallel.getQuietly(future, 20000,
                    Collections.<EpisodeRef>emptyList());
            for (final EpisodeRef ep : list) {
                if (ep != null && seen.add(ep.season + "|" + ep.episode)) {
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
                    "لم يتم العثور على حلقات لهذا المسلسل على ArabSeed.");
        }
        return details;
    }

    private static List<EpisodeRef> episodes(final String html, final String pageUrl,
                                             final String seriesId, final int season,
                                             final String defaultPoster) {
        final List<EpisodeRef> list = new ArrayList<>();
        final Matcher ul = EPISODES_LIST.matcher(html);
        Matcher anchors = null;
        if (ul.find()) {
            anchors = ANCHOR_BLOCK.matcher(ul.group(1));
        }
        if (anchors != null) {
            while (anchors.find()) {
                final String rawHref = Html.decode(anchors.group(1));
                final String link = Urls.resolve(pageUrl, rawHref);
                if (link == null) {
                    continue;
                }
                final String decoded = Urls.decode(link);
                if (!decoded.contains("arabepisode") && !decoded.contains("/episode-")
                        && !decoded.contains("الحلقة") && !decoded.contains("/watch")) {
                    continue;
                }
                final String body = anchors.group(2);
                int ep = episodeNumber(body);
                if (ep <= 0) {
                    ep = episodeNumber(decoded);
                }
                if (ep <= 0) {
                    continue;
                }
                list.add(new EpisodeRef(link, seriesId, "الحلقة " + ep, defaultPoster,
                        season, ep, 0));
            }
        }
        return list;
    }

    private static int episodeNumber(final String value) {
        if (value == null) {
            return 0;
        }
        final Matcher badge = EPI_NUM.matcher(value);
        if (badge.find()) {
            final int parsed = parseDigits(badge.group(1));
            if (parsed > 0) {
                return parsed;
            }
        }
        final Matcher title = TITLE_EPISODE.matcher(Html.text(value));
        if (title.find()) {
            final int parsed = parseDigits(title.group(1));
            if (parsed > 0) {
                return parsed;
            }
        }
        String plain = Urls.decode(value);
        while (plain.endsWith("/")) {
            plain = plain.substring(0, plain.length() - 1);
        }
        final Matcher url = URL_EPISODE.matcher(plain);
        if (url.find()) {
            return parseDigits(url.group(1));
        }
        return 0;
    }

    private static int seasonNumber(final String value) {
        if (value == null || value.isEmpty()) {
            return 0;
        }
        final String text = Html.text(value);
        final Matcher title = TITLE_SEASON.matcher(text);
        if (title.find()) {
            final Integer word = SEASON_WORDS.get(title.group(1));
            if (word != null) {
                return word;
            }
            final int parsed = parseDigits(title.group(1));
            if (parsed > 0) {
                return parsed;
            }
        }
        for (final Map.Entry<String, Integer> entry : SEASON_WORDS.entrySet()) {
            final String word = entry.getKey();
            if (text.contains("الموسم-" + word) || text.contains("الموسم_" + word)
                    || text.contains("الموسم " + word)) {
                return entry.getValue();
            }
        }
        return 0;
    }

    private static int parseDigits(final String raw) {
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

    private static final class ShowGroup {
        final String title;
        String poster;
        final String repLink;
        final String year;

        ShowGroup(final String title, final String poster, final String repLink,
                  final String year) {
            this.title = title;
            this.poster = poster;
            this.repLink = repLink;
            this.year = year;
        }
    }
}
