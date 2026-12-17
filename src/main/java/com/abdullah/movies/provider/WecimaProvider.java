package com.abdullah.movies.provider;

import com.abdullah.movies.model.EpisodeRef;
import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.model.MediaItem;
import com.abdullah.movies.model.SeriesDetails;
import com.abdullah.movies.resolver.ResolvedStream;
import com.abdullah.movies.resolver.Resolvers;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.Parallel;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;
import com.abdullah.movies.util.Wp;

import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Response;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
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
 * WeCima / MyCima: a large Arabic catalogue of movies and series.
 *
 * <p>The site is a normal WordPress theme. Search results and episode pages are plain HTML;
 * a series page exposes its seasons as AJAX form posts, and each episode page carries the
 * server list in {@code data-watch} attributes. The supported embed hosts are resolved by
 * {@link Resolvers}.</p>
 */
public final class WecimaProvider implements Provider {

    public static final String ID = "wecima";
    public static final String DEFAULT_BASE = "https://mycima.fly";

    /** Working mirrors tried in order when the configured domain stops responding. */
    private static final String[] MIRRORS = {
            "https://mycima.fly",
            "https://mycima.cx",
            "https://mycima.live",
            "https://mycima.team"
    };

    private static final Pattern ITEM = Pattern.compile(
            "<div class=\"GridItem\">", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANCHOR = Pattern.compile(
            "<a[^>]*href=\"([^\"]+)\"[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE_ATTR = Pattern.compile(
            "<a[^>]*title=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern STRONG = Pattern.compile(
            "<strong[^>]*>(.*?)</strong>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern POSTER = Pattern.compile(
            "(?:data-lazy-style|style)=\"[^\"]*url\\(([^)]+)\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern DATA_SRC = Pattern.compile(
            "data-src=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern YEAR = Pattern.compile(
            "class=\"year\"[^>]*>\\s*\\(?\\s*(\\d{4})", Pattern.CASE_INSENSITIVE);
    private static final Pattern SERIES_LINK = Pattern.compile(
            "class=\"Series--Section\"[^>]*>\\s*<a[^>]*href=\"([^\"]+)\"",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern SERIES_TITLE = Pattern.compile(
            "class=\"Series--Section\"[^>]*>\\s*<a[^>]*>\\s*<h2[^>]*>(.*?)</h2>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern H1 = Pattern.compile(
            "<h1[^>]*>(.*?)</h1>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern OG_IMAGE = Pattern.compile(
            "<meta[^>]*property=\"og:image\"[^>]*content=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern STORY = Pattern.compile(
            "class=\"StoryMovieContent\"[^>]*>(.*?)</div>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern AJAX_BASE = Pattern.compile(
            "var\\s+AjaxtURL\\s*=\\s*\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern POST_ID = Pattern.compile(
            "Single/Episodes\\.php.*?post_id:\\s*['\"](\\d+)['\"]",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern SHORTLINK = Pattern.compile(
            "rel=\"shortlink\"[^>]*href=\"[^\"]*p=(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEASONS = Pattern.compile(
            "<div class=\"SeasonsList\">(.*?)</div>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern SEASON = Pattern.compile(
            "<a[^>]*data-season=\"([^\"]*)\"[^>]*>(.*?)</a>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern EPISODES = Pattern.compile(
            "<a[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern EPISODE_TITLE = Pattern.compile(
            "<episodetitle[^>]*>(.*?)</episodetitle>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern WATCH = Pattern.compile(
            "data-watch=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern MARKER = Pattern.compile(
            "(?i)الحلقة\\s*\\S*|الموسم\\s+\\S+|والاخيرة|مترجم(?:ة)?|مدبلج(?:ة)?"
                    + "|اون\\s*لاين|أون\\s*لاين|كامل|جميع\\s+الحلقات");
    private static final Pattern EPISODE_MARKER = Pattern.compile(
            "(?i)الحلقة\\s*\\S*|الموسم\\s+\\S+|والاخيرة"
                    + "|اون\\s*لاين|أون\\s*لاين|كامل|جميع\\s+الحلقات");
    private static final String[][] ARABIC_SEASONS = {
            {"الأول", "الاول"},
            {"الثاني"},
            {"الثالث"},
            {"الرابع"},
            {"الخامس"},
            {"السادس"},
            {"السابع"},
            {"الثامن"},
            {"التاسع"},
            {"العاشر"}
    };

    private final String baseUrl;
    private volatile String activeBase;

    public WecimaProvider(final String baseUrl) {
        String base = Text.empty(baseUrl) ? DEFAULT_BASE : baseUrl.trim();
        if (Urls.https(base) == null) {
            base = DEFAULT_BASE;
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        // The old wecima.lifestyle / wecima.poker domains redirect into a Cloudflare
        // challenge and never load. Users who kept the old setting are moved to the
        // working MyCima domain automatically.
        final String host = Urls.hostOf(base);
        if (host != null && (host.contains("wecima.lifestyle") || host.contains("wecima.poker"))) {
            base = DEFAULT_BASE;
        }
        this.baseUrl = base;
        this.activeBase = base;
    }

    private List<Block> searchHtml(final Downloader downloader, final String query) throws Exception {
        Exception last = null;
        final List<String> bases = new ArrayList<>();
        bases.add(activeBase);
        for (final String mirror : MIRRORS) {
            if (!bases.contains(mirror)) {
                bases.add(mirror);
            }
        }
        for (final String base : bases) {
            try {
                final Response response = Http.get(downloader,
                        base + "/filtering/?keywords=" + Urls.encode(query)
                                + "&Rated=&genre=&release-years=&category=&quality=&country=&language=",
                        headers(base + "/"));
                final String html = checked(response.responseBody(), "صفحة البحث في Wecima");
                final String origin = Http.origin(Http.finalUrl(response, base));
                if (!origin.isEmpty()) {
                    activeBase = origin;
                }
                return parseBlocks(html);
            } catch (final Exception e) {
                last = e;
            }
        }
        if (last != null) {
            throw last;
        }
        return Collections.emptyList();
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Wecima";
    }

    @Override
    public List<MediaItem> search(final Downloader downloader, final String query) throws Exception {
        final List<Block> blocks = new ArrayList<>();
        final Set<String> seenBlocks = new LinkedHashSet<>();
        final String lower = query == null ? "" : query.toLowerCase(Locale.ROOT);
        final boolean wantDubbed = !lower.contains("مدبلج") && !lower.contains("dubbed")
                && !lower.contains("دبلجة");
        // Fetch the dubbed search in parallel with the normal one.
        final Future<List<Block>> baseFuture = Parallel.submit(
                () -> searchHtml(downloader, query));
        final Future<List<Block>> dubbedFuture = wantDubbed ? Parallel.submit(
                () -> searchHtml(downloader, query + " مدبلج")) : null;
        for (final Block block : Parallel.get(baseFuture, 25000,
                Collections.<Block>emptyList())) {
            if (block.url != null && seenBlocks.add(block.url)) {
                blocks.add(block);
            }
        }
        // Dubbed copies are often published as their own page under a slightly different
        // title. Fetch them explicitly too so every dubbing edition is listed separately.
        if (dubbedFuture != null) {
            for (final Block block : Parallel.getQuietly(dubbedFuture, 25000,
                    Collections.<Block>emptyList())) {
                if (block.url != null && seenBlocks.add(block.url)) {
                    blocks.add(block);
                }
            }
        }
        final Map<String, Block> movies = new LinkedHashMap<>();
        final Map<String, Block> series = new LinkedHashMap<>();
        for (final Block block : blocks) {
            if (block.url == null || block.title.isEmpty()) {
                continue;
            }
            if (isSeries(block)) {
                series.putIfAbsent(seriesKey(block.title), block);
            } else {
                movies.putIfAbsent(movieKey(block.title), block);
            }
        }

        final List<MediaItem> items = new ArrayList<>();
        for (final Block block : movies.values()) {
            final MediaItem item = movieItem(block);
            if (item != null) {
                items.add(item);
            }
        }
        for (final Block block : series.values()) {
            final MediaItem item = seriesItem(block);
            if (item != null) {
                items.add(item);
            }
        }
        return items;
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) throws Exception {
        final String pageUrl = Urls.https(mediaId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط عنصر Wecima غير صالح.");
        }
        final Response response = Http.get(downloader, pageUrl, headers(activeBase + "/"));
        final String html = checked(response.responseBody(), "صفحة Wecima");
        final String finalPage = Http.finalUrl(response, pageUrl);
        final String origin = Http.origin(finalPage);
        if (!origin.isEmpty()) {
            activeBase = origin;
        }

        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();
        details.title = title(html, seriesId, titleHint);
        details.poster = poster(html);
        details.description = story(html);

        final Set<String> embeds = new LinkedHashSet<>();
        final Matcher watch = WATCH.matcher(html);
        while (watch.find()) {
            final String url = Urls.https(watch.group(1));
            if (url != null) {
                embeds.add(url);
            }
        }
        if (embeds.isEmpty()) {
            throw new IllegalStateException(
                    "لا توجد سيرفرات مشاهدة متاحة لهذا العنصر على Wecima حاليًا.");
        }

        final List<ResolvedStream> resolved = Resolvers.resolve(downloader,
                new ArrayList<>(embeds), Math.max(8, embeds.size()), origin + "/");
        int index = 0;
        for (final ResolvedStream stream : resolved) {
            if (stream == null || stream.url == null) {
                continue;
            }
            if (HlsExposure.looksLikeHls(stream.url)) {
                // Split master playlists so every quality and embedded audio language
                // becomes selectable instead of silently playing the default rendition.
                if (!HlsExposure.expose(downloader, stream.url, stream.headers,
                        stream.server, details)) {
                    if (Text.empty(details.hlsUrl)) {
                        details.hlsUrl = stream.url;
                        details.manifestHeaders = stream.headers;
                    }
                }
                continue;
            }
            final org.schabi.newpipe.extractor.stream.VideoStream video =
                    MediaDetails.video("wecima_" + index++, stream.url, stream.quality,
                            stream.headers, stream.server);
            if (video != null) {
                details.videoStreams.add(video);
            }
        }
        if (details.videoStreams.isEmpty() && Text.empty(details.hlsUrl)) {
            throw new IllegalStateException(
                    "السيرفرات المتاحة لهذا العنصر غير مدعومة حاليًا. جرّب مصدرًا آخر.");
        }
        details.hlsUrl = details.hlsUrl == null ? "" : details.hlsUrl;
        return details;
    }

    @Override
    public SeriesDetails series(final Downloader downloader, final String seriesId,
                                final String titleHint) throws Exception {
        final String episodeUrl = Urls.https(seriesId);
        if (episodeUrl == null) {
            throw new IllegalArgumentException("رابط المسلسل غير صالح.");
        }
        final Response first = Http.get(downloader, episodeUrl, headers(activeBase + "/"));
        final String firstHtml = checked(first.responseBody(), "صفحة المسلسل في Wecima");
        String pageUrl = Http.finalUrl(first, episodeUrl);
        String html = firstHtml;

        final Matcher seriesLink = SERIES_LINK.matcher(firstHtml);
        if (seriesLink.find()) {
            final String url = Urls.https(seriesLink.group(1));
            if (url != null && !url.equals(pageUrl)) {
                final Response seriesResponse = Http.get(downloader, url,
                        headers(activeBase + "/"));
                html = checked(seriesResponse.responseBody(), "صفحة المسلسل في Wecima");
                pageUrl = Http.finalUrl(seriesResponse, url);
            }
        }
        final String origin = Http.origin(pageUrl);
        if (!origin.isEmpty()) {
            activeBase = origin;
        }

        final SeriesDetails details = new SeriesDetails();
        details.title = seriesTitle(html, titleHint);
        details.poster = poster(html);
        details.description = story(html);
        details.uploader = displayName();

        final String ajaxBase = firstNonEmpty(
                JsUnpackerLike.find(AJAX_BASE, html),
                activeBase + "/wp-content/themes/mycima/Ajaxt/");
        String postId = JsUnpackerLike.find(POST_ID, html);
        if (postId == null) {
            postId = JsUnpackerLike.find(SHORTLINK, html);
        }

        final List<Season> seasons = seasons(html);
        final Set<String> seen = new LinkedHashSet<>();
        if (!seasons.isEmpty() && postId != null && !postId.isEmpty()) {
            int fallback = 1;
            for (final Season season : seasons) {
                final int number = season.number > 0 ? season.number : fallback++;
                String episodesHtml = null;
                if (!season.dataSeason.isEmpty()) {
                    try {
                        final Map<String, String> form = new LinkedHashMap<>();
                        form.put("season", season.dataSeason);
                        form.put("post_id", postId);
                        episodesHtml = Http.postForm(downloader,
                                trimSlashes(ajaxBase) + "/Single/Episodes.php",
                                form, ajaxHeaders(pageUrl));
                    } catch (final Exception ignored) {
                        // fall back to the episodes embedded in the page
                    }
                }
                if (episodesHtml == null) {
                    episodesHtml = episodesSection(html);
                }
                addEpisodes(details, episodesHtml, pageUrl, number, seen);
            }
        } else {
            addEpisodes(details, episodesSection(html), pageUrl, 1, seen);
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
            throw new IllegalStateException("لم يُعثر على حلقات لهذا المسلسل على Wecima.");
        }
        return details;
    }

    // ------------------------------------------------------------------
    // Search helpers
    // ------------------------------------------------------------------

    private List<Block> parseBlocks(final String html) {
        final String[] parts = ITEM.split(html);
        final List<Block> blocks = new ArrayList<>();
        for (int i = 1; i < parts.length; i++) {
            final String chunk = parts[i];
            final Matcher anchor = ANCHOR.matcher(chunk);
            if (!anchor.find()) {
                continue;
            }
            final String url = Urls.https(anchor.group(1));
            if (url == null) {
                continue;
            }
            String title = "";
            final Matcher titleAttr = TITLE_ATTR.matcher(chunk);
            if (titleAttr.find()) {
                title = htmlText(titleAttr.group(1));
            }
            if (title.isEmpty()) {
                final Matcher strong = STRONG.matcher(chunk);
                if (strong.find()) {
                    title = htmlText(strong.group(1));
                }
            }
            if (title.isEmpty()) {
                continue;
            }
            String poster = null;
            final Matcher style = POSTER.matcher(chunk);
            if (style.find()) {
                poster = Urls.https(style.group(1).replace("\"", "").trim());
            }
            if (poster == null) {
                final Matcher src = DATA_SRC.matcher(chunk);
                if (src.find()) {
                    poster = Urls.https(src.group(1));
                }
            }
            final Matcher yearMatcher = YEAR.matcher(chunk);
            final String year = yearMatcher.find() ? yearMatcher.group(1) : yearOf(title);
            blocks.add(new Block(url, title, poster, year,
                    chunk.contains("Episode--number")));
        }
        return blocks;
    }

    private MediaItem movieItem(final Block block) {
        final String title = cleanName(block.title);
        if (title.isEmpty()) {
            return null;
        }
        return new MediaItem(id(), block.url, title, block.poster, block.year,
                MediaItem.MOVIE, null);
    }

    private MediaItem seriesItem(final Block block) {
        final String title = seriesDisplayTitle(block.title);
        if (title.isEmpty()) {
            return null;
        }
        return new MediaItem(id(), block.url, title, block.poster, block.year,
                MediaItem.SERIES, null);
    }

    private static boolean isSeries(final Block block) {
        return block.episode || block.title.contains("مسلسل")
                || block.title.contains("الحلقة") || block.title.contains("انمي")
                || block.title.contains("أنمي");
    }

    private static String seriesKey(final String title) {
        final String flavor = Wp.flavorKey(title);
        return MARKER.matcher(title).replaceAll(" ").replaceAll("\\s+", " ")
                .trim().toLowerCase(Locale.ROOT) + flavor;
    }

    private static String movieKey(final String title) {
        return cleanName(title).toLowerCase(Locale.ROOT);
    }

    private static String cleanName(final String raw) {
        String value = htmlText(raw);
        value = value.replaceFirst("^مشاهدة\\s+", "");
        value = value.replaceFirst("^(?:مسلسل|فيلم|حلقات)\\s+", "");
        value = value.replaceFirst("\\s+اون\\s*لاين.*$", "");
        value = value.replaceFirst("\\s+أون\\s*لاين.*$", "");
        return value.trim();
    }

    private static String seriesDisplayTitle(final String raw) {
        String value = htmlText(raw);
        value = value.replaceFirst("^مشاهدة\\s+", "");
        value = EPISODE_MARKER.matcher(value).replaceAll(" ").replaceAll("\\s+", " ").trim();
        value = value.replaceFirst("^(?:مسلسل|فيلم|حلقات)\\s+", "");
        return value.trim();
    }

    // ------------------------------------------------------------------
    // Series helpers
    // ------------------------------------------------------------------

    private static List<Season> seasons(final String html) {
        final List<Season> seasons = new ArrayList<>();
        final Matcher list = SEASONS.matcher(html);
        if (!list.find()) {
            return seasons;
        }
        final Matcher matcher = SEASON.matcher(list.group(1));
        int fallback = 1;
        while (matcher.find()) {
            final String text = htmlText(matcher.group(2));
            final String dataSeason = matcher.group(1) == null ? "" : matcher.group(1).trim();
            final int number = seasonNumber(text, fallback++);
            seasons.add(new Season(dataSeason, text, number));
        }
        return seasons;
    }

    private void addEpisodes(final SeriesDetails details, final String html,
                             final String seriesUrl, final int seasonNumber,
                             final Set<String> seen) {
        if (html == null || html.isEmpty()) {
            return;
        }
        final Matcher matcher = EPISODES.matcher(html);
        int position = 0;
        while (matcher.find()) {
            final String url = Urls.https(matcher.group(1));
            if (url == null || !seen.add(url)) {
                continue;
            }
            final String inner = matcher.group(2);
            final Matcher titleMatcher = EPISODE_TITLE.matcher(inner);
            if (!titleMatcher.find() && !inner.toLowerCase(Locale.ROOT).contains("hoverable")) {
                continue;
            }
            position++;
            String name = titleMatcher.find(0) ? htmlText(titleMatcher.group(1))
                    : htmlText(inner);
            name = Text.clean(name);
            int number = firstNumber(name);
            if (number <= 0) {
                number = position;
            }
            details.episodes.add(new EpisodeRef(url, seriesUrl,
                    name.isEmpty() ? "الحلقة " + number : name,
                    details.poster, seasonNumber, number, 0));
        }
    }

    private static String episodesSection(final String html) {
        final int start = html.indexOf("class=\"EpisodesList\"");
        if (start < 0) {
            return "";
        }
        final int open = html.indexOf('>', start);
        final int end = html.indexOf("</div>", open);
        return open < 0 ? "" : html.substring(open + 1, end < 0 ? html.length() : end);
    }

    private String title(final String html, final String seriesId, final String hint) {
        if (seriesId != null && !seriesId.isEmpty()) {
            final String show = seriesTitle(html, null);
            // The selected episode's title is the reliable one; the page itself also links
            // to the latest episode of the season, which would show the wrong number.
            if (!Text.empty(hint) && !hint.equals(show)) {
                return Text.clean(show + " - " + hint);
            }
            final Matcher episode = EPISODE_TITLE.matcher(html);
            if (episode.find()) {
                return Text.clean(show + " - " + htmlText(episode.group(1)));
            }
            return Text.clean(show);
        }
        final Matcher h1 = H1.matcher(html);
        if (h1.find()) {
            final String value = cleanName(htmlText(h1.group(1)));
            if (!value.isEmpty()) {
                return value;
            }
        }
        return Text.empty(hint) ? "Wecima" : Text.clean(hint);
    }

    private static String seriesTitle(final String html, final String hint) {
        final Matcher series = SERIES_TITLE.matcher(html);
        if (series.find()) {
            final String value = htmlText(series.group(1)).replaceFirst("^حلقات\\s+", "");
            if (!Text.empty(value)) {
                return cleanName(value);
            }
        }
        final Matcher h1 = H1.matcher(html);
        if (h1.find()) {
            final String value = cleanName(htmlText(h1.group(1)));
            if (!value.isEmpty()) {
                return value.replaceFirst("^حلقات\\s+", "");
            }
        }
        return Text.empty(hint) ? "Wecima" : Text.clean(hint);
    }

    private static String poster(final String html) {
        final Matcher matcher = OG_IMAGE.matcher(html);
        return matcher.find() ? Urls.https(htmlText(matcher.group(1))) : null;
    }

    private static String story(final String html) {
        final Matcher matcher = STORY.matcher(html);
        return matcher.find() ? Text.clean(htmlText(matcher.group(1))) : "";
    }

    private static int seasonNumber(final String text, final int fallback) {
        final int digits = firstNumber(text);
        if (digits > 0) {
            return digits;
        }
        for (int i = 0; i < ARABIC_SEASONS.length; i++) {
            for (final String alias : ARABIC_SEASONS[i]) {
                if (text.contains(alias)) {
                    return i + 1;
                }
            }
        }
        return fallback;
    }

    private static int firstNumber(final String text) {
        final Matcher matcher = Pattern.compile("\\d+").matcher(text);
        if (!matcher.find()) {
            return 0;
        }
        try {
            return Integer.parseInt(matcher.group());
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    private static String trimSlashes(final String value) {
        String out = value == null ? "" : value.trim();
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    private static String firstNonEmpty(final String... values) {
        for (final String value : values) {
            if (!Text.empty(value)) {
                return value.trim();
            }
        }
        return "";
    }

    private static String yearOf(final String text) {
        final Matcher matcher = Pattern.compile("\\b(19\\d{2}|20\\d{2})\\b").matcher(text);
        return matcher.find() ? matcher.group(1) : "";
    }

    private Map<String, String> headers(final String referer) {
        final Map<String, String> headers = new HashMap<>();
        headers.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        headers.put("Accept-Language", "ar-EG,ar;q=0.9,en-US;q=0.8,en;q=0.7");
        headers.put("Referer", referer);
        return headers;
    }

    private Map<String, String> ajaxHeaders(final String referer) {
        final Map<String, String> headers = headers(referer);
        headers.put("Accept", "application/json, text/javascript, */*; q=0.01");
        headers.put("X-Requested-With", "XMLHttpRequest");
        return headers;
    }

    private static String checked(final String html, final String what) {
        if (html == null || html.trim().isEmpty()) {
            throw new IllegalStateException("لم تُرجع " + what + " أي محتوى.");
        }
        final String lower = html.toLowerCase(Locale.ROOT);
        if (lower.contains("just a moment") || lower.contains("cf-challenge")) {
            throw new IllegalStateException(
                    "Wecima يحظر الطلب بفحص أمني حاليًا. حاول لاحقًا.");
        }
        return html;
    }

    private static String htmlText(final String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw;
        for (int i = 0; i < 2; i++) {
            value = value.replace("&amp;", "&").replace("&quot;", "\"")
                    .replace("&#039;", "'").replace("&apos;", "'")
                    .replace("&lt;", "<").replace("&gt;", ">")
                    .replace("&nbsp;", " ");
        }
        value = value.replaceAll("<[^>]+>", " ");
        return Text.clean(value);
    }

    private static final class Block {
        final String url;
        final String title;
        final String poster;
        final String year;
        final boolean episode;

        Block(final String url, final String title, final String poster, final String year,
              final boolean episode) {
            this.url = url;
            this.title = title;
            this.poster = poster;
            this.year = year;
            this.episode = episode;
        }
    }

    private static final class Season {
        final String dataSeason;
        final String title;
        final int number;

        Season(final String dataSeason, final String title, final int number) {
            this.dataSeason = dataSeason;
            this.title = title;
            this.number = number;
        }
    }

    /** Tiny wrapper so the regex helpers above stay readable. */
    private static final class JsUnpackerLike {
        private JsUnpackerLike() {
        }

        static String find(final Pattern pattern, final String value) {
            if (value == null) {
                return null;
            }
            final Matcher matcher = pattern.matcher(value);
            return matcher.find() ? matcher.group(1) : null;
        }
    }
}
