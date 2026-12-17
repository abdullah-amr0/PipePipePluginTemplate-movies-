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

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MySeed (the current ArabSeed domain): a large Arabic catalogue of subtitled and dubbed
 * movies, series and cartoons.
 *
 * <p>Search results are normal WordPress posts. Episodes link to a {@code /selary/} series
 * page, whose season pages carry the complete episode list as JSON-LD. Playback uses the
 * {@code /watch/} page (all watch servers) and the {@code /download/} page, whose direct
 * "MySeed" server exposes the same title in 1080p, 720p and 480p.</p>
 */
public final class MySeedProvider implements Provider {

    public static final String ID = "myseed";
    public static final String DEFAULT_BASE = "https://myseed.sbs";

    private static final Pattern ANCHOR = Pattern.compile("<a\\b([^>]*)>(.*?)</a>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern DATA_SRC =
            Pattern.compile("data-src=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern CATEGORY = Pattern.compile(
            "class=\"post__category[^\"]*\"[^>]*>(.*?)</div>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern H3 = Pattern.compile("<h3[^>]*>(.*?)</h3>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern H1 = Pattern.compile("<h1[^>]*>(.*?)</h1>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE_TAG = Pattern.compile("<title[^>]*>(.*?)</title>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern OG_IMAGE = Pattern.compile(
            "<meta[^>]*property=\"og:image\"[^>]*content=\"([^\"]+)\"",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern META_DESCRIPTION = Pattern.compile(
            "<meta[^>]*name=\"description\"[^>]*content=\"([^\"]*)\"",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SELARY = Pattern.compile(
            "<a[^>]*href=\"(https?://[^\"]*/selary/[^\"]+)\"[^>]*>(.*?)</a>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern WATCH_ITEM = Pattern.compile(
            "<li\\b([^>]*data-link=\"[^\"]+\"[^>]*)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern IFRAME_SRC = Pattern.compile(
            "<iframe[^>]*src=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern SOURCE_SRC = Pattern.compile(
            "<source[^>]*src=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern MP4 = Pattern.compile(
            "https?://[^\"'\\s<>]+\\.mp4[^\"'\\s<>]*", Pattern.CASE_INSENSITIVE);
    private static final Pattern DOWNLOAD_TAB = Pattern.compile(
            "<div class=\"tab__inner[^>]*data-quality=\"(\\d+)\"[^>]*>(.*?)(?=<div class=\"tab__inner|$)",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern DOWNLOAD_LINK = Pattern.compile(
            "href=\"(https?://[^\"]*/l/[A-Za-z0-9_\\-+/=]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern LD_JSON = Pattern.compile(
            "<script type=\"application/ld\\+json\">(.*?)</script>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern YEAR = Pattern.compile("\\b(19\\d{2}|20\\d{2})\\b");
    private static final Pattern EPISODE_MARKER = Pattern.compile(
            "(?i)الحلقة\\s*\\S+|الموسم\\s+\\S+"
                    + "|الحادية?\\s+عشرة|الثانية?\\s+عشرة|الاول[يى]|الأول[يى]|الاخير[ةه]|الأخير[ةه]"
                    + "|الثاني(?:ة)?|الثالث(?:ة)?|الرابع(?:ة)?|الخامس(?:ة)?|السادس(?:ة)?"
                    + "|السابع(?:ة)?|الثامن(?:ة)?|التاسع(?:ة)?|العاشر(?:ة)?|عشر(?:ة)?"
                    + "|مترجم(?:ة)?|مدبلج(?:ة)?"
                    + "|اون\\s*لاين|أون\\s*لاين|كامل|جميع\\s+الحلقات");
    private static final Pattern SEASON_MARKER = Pattern.compile(
            "(?i)\\bS\\d{1,2}\\b|الموسم\\s+(?:الاول|الأول|الثاني|الثالث|الرابع|الخامس"
                    + "|السادس|السابع|الثامن|التاسع|العاشر|\\d+)");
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

    public MySeedProvider(final String baseUrl) {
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
        return "MySeed";
    }

    @Override
    public List<MediaItem> search(final Downloader downloader, final String query) throws Exception {
        // Dubbed releases are separate pages on MySeed. Search for them at the same time
        // as the normal query so an Arabic viewer does not silently get only the subtitled
        // version and the extra request does not double the latency.
        final String lower = query == null ? "" : query.toLowerCase(Locale.ROOT);
        final boolean wantDubbed = !lower.contains("مدبلج") && !lower.contains("dubbed");
        final Future<List<Block>> baseFuture = Parallel.submit(
                () -> parseBlocks(searchHtml(downloader, query)));
        final Future<List<Block>> dubbedFuture = wantDubbed ? Parallel.submit(() -> {
            final List<Block> extra = new ArrayList<>();
            for (final Block block : parseBlocks(searchHtml(downloader, query + " مدبلج"))) {
                if (block.title.contains("مدبلج") && matchesQuery(block.title, query)) {
                    extra.add(block);
                }
            }
            return extra;
        }) : null;
        final List<Block> blocks = new ArrayList<>(
                Parallel.get(baseFuture, 25000, Collections.<Block>emptyList()));
        if (dubbedFuture != null) {
            blocks.addAll(Parallel.getQuietly(dubbedFuture, 25000,
                    Collections.<Block>emptyList()));
        }
        if (blocks.isEmpty()) {
            return Collections.emptyList();
        }

        final Map<String, Block> movies = new LinkedHashMap<>();
        final Map<String, Block> series = new LinkedHashMap<>();
        for (final Block block : blocks) {
            if (block.url == null || block.title.isEmpty()) {
                continue;
            }
            if (isAudio(block)) {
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
        items.addAll(seriesItems(downloader, new ArrayList<>(series.values())));
        return items;
    }

    private String searchHtml(final Downloader downloader, final String query) throws Exception {
        final String url = activeBase + "/find/?word=" + Urls.encode(query);
        final Response response = Http.get(downloader, url, headers(activeBase + "/"));
        final String html = checked(response.responseBody(), "صفحة البحث في MySeed");
        rememberOrigin(Http.finalUrl(response, activeBase));
        return html;
    }

    private static boolean matchesQuery(final String title, final String query) {
        final String lowerTitle = title.toLowerCase(Locale.ROOT);
        final String lowerQuery = query.toLowerCase(Locale.ROOT);
        boolean shortToken = false;
        for (final String token : lowerQuery.split("[\\s:.,!?()\\[\\]\\-]+")) {
            if (token.length() >= 4 && lowerTitle.contains(token)) {
                return true;
            }
            if (token.length() >= 2 && lowerTitle.contains(token)) {
                shortToken = true;
            }
        }
        return shortToken && lowerQuery.replaceAll("[\\s:.,!?()\\[\\]\\-]+", "").length() < 6;
    }

    private List<MediaItem> seriesItems(final Downloader downloader, final List<Block> blocks) {
        if (blocks.isEmpty()) {
            return Collections.emptyList();
        }
        final int count = Math.min(blocks.size(), 10);
        final List<Callable<MediaItem>> tasks = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            final Block block = blocks.get(i);
            tasks.add(() -> seriesItem(downloader, block));
        }

        final Map<String, MediaItem> unique = new LinkedHashMap<>();
        final ExecutorService pool = Executors.newFixedThreadPool(
                Math.min(4, tasks.size()), runnable -> {
                    final Thread thread = new Thread(runnable, "myseed-search");
                    thread.setDaemon(true);
                    return thread;
                });
        try {
            final List<Future<MediaItem>> futures = pool.invokeAll(tasks, 25, TimeUnit.SECONDS);
            for (final Future<MediaItem> future : futures) {
                try {
                    if (!future.isCancelled()) {
                        final MediaItem item = future.get();
                        if (item != null) {
                            unique.putIfAbsent(item.id, item);
                        }
                    }
                } catch (final Exception ignored) {
                    // one broken result must not hide the others
                }
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        return new ArrayList<>(unique.values());
    }

    private MediaItem seriesItem(final Downloader downloader, final Block block) {
        try {
            if (block.url.contains("/selary/")) {
                return new MediaItem(id(), block.url, seriesDisplayTitle(block.title),
                        block.poster, yearOf(block.title), MediaItem.SERIES, null);
            }
            final String html = checked(Http.body(downloader, block.url, headers(activeBase + "/")),
                    "صفحة MySeed");
            final String seriesUrl = seriesRoot(html, block.url);
            if (Urls.https(seriesUrl) == null) {
                return null;
            }
            return new MediaItem(id(), Urls.https(seriesUrl), seriesDisplayTitle(block.title),
                    block.poster != null ? block.poster : poster(html), yearOf(block.title),
                    MediaItem.SERIES, null);
        } catch (final Exception e) {
            return null;
        }
    }

    /** Finds the root {@code /selary/} link on an episode page, preferring the show page. */
    private static String seriesRoot(final String html, final String fallback) {
        final Matcher matcher = SELARY.matcher(html);
        String first = null;
        while (matcher.find()) {
            final String url = htmlText(matcher.group(1));
            final String text = htmlText(matcher.group(2));
            if (first == null) {
                first = url;
            }
            if (!text.contains("الموسم") && !text.toLowerCase(Locale.ROOT).contains("season")
                    && !url.contains("season")) {
                return url;
            }
        }
        return first != null ? first : fallback;
    }

    private MediaItem movieItem(final Block block) {
        final String title = movieDisplayTitle(block.title);
        if (title.isEmpty() || Urls.https(block.url) == null) {
            return null;
        }
        return new MediaItem(id(), Urls.https(block.url), title,
                Urls.https(block.poster), yearOf(title), MediaItem.MOVIE, null);
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) throws Exception {
        final String pageUrl = Urls.https(mediaId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط عنصر MySeed غير صالح.");
        }
        final Response response = Http.get(downloader, pageUrl, headers(activeBase + "/"));
        final String html = checked(response.responseBody(), "صفحة MySeed");
        final String finalPage = Http.finalUrl(response, pageUrl);
        rememberOrigin(finalPage);

        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();
        details.title = seriesId == null
                ? movieDisplayTitle(title(html, titleHint))
                : episodeDisplayTitle(title(html, titleHint));
        details.poster = poster(html);
        details.description = description(html);

        final List<String> embeds = new ArrayList<>();
        try {
            final String watch = Http.body(downloader, watchUrl(finalPage),
                    headers(activeBase + "/"));
            collectWatch(downloader, watch, watchUrl(finalPage), details, embeds);
        } catch (final Exception ignored) {
            // the download page below can still provide a quality
        }

        try {
            final String download = Http.body(downloader, downloadUrl(finalPage),
                    headers(activeBase + "/"));
            addDownloadQualities(downloader, download, finalPage, details);
        } catch (final Exception ignored) {
            // the watch server remains usable
        }

        if (!embeds.isEmpty()) {
            final List<ResolvedStream> resolved = Resolvers.resolve(downloader, embeds, 6);
            for (final ResolvedStream stream : resolved) {
                if (stream.url == null) {
                    continue;
                }
                if (HlsExposure.looksLikeHls(stream.url)) {
                    if (!HlsExposure.expose(downloader, stream.url, stream.headers,
                            stream.server, details) && Text.empty(details.hlsUrl)) {
                        details.hlsUrl = stream.url;
                        details.manifestHeaders = stream.headers;
                    }
                } else {
                    final String quality = Text.empty(stream.quality) ? "Auto" : stream.quality;
                    final VideoStream video = MediaDetails.video(
                            "msx" + details.videoStreams.size(), stream.url, quality,
                            stream.headers, stream.server);
                    if (video != null) {
                        details.videoStreams.add(video);
                    }
                }
            }
        }

        if (details.videoStreams.isEmpty() && Text.empty(details.hlsUrl)) {
            throw new IllegalStateException("لم تُرجع سيرفرات MySeed ملفًا قابلًا للتشغيل حاليًا.");
        }
        details.hlsUrl = details.hlsUrl == null ? "" : details.hlsUrl;
        return details;
    }

    private void collectWatch(final Downloader downloader, final String html, final String watchUrl,
                              final MediaDetails details, final List<String> embeds) {
        final Matcher items = WATCH_ITEM.matcher(html);
        while (items.find()) {
            final String attributes = items.group(1);
            final String link = attr(attributes, "data-link");
            if (link == null || link.trim().isEmpty()) {
                continue;
            }
            final String quality = qualityLabel(attr(attributes, "data-qu"));
            final String server = firstNonEmpty(attr(attributes, "data-server-name"), "MySeed");
            if (link.contains("/vids.php?t=")) {
                addDirectWatch(downloader, absolute(link, watchUrl), quality, server, details);
            } else {
                final String embed = decodeEmbed(absolute(link, watchUrl));
                if (embed != null && Resolvers.supported(embed)) {
                    embeds.add(embed);
                }
            }
        }
    }

    private void addDirectWatch(final Downloader downloader, final String vidsUrl,
                                final String quality, final String server,
                                final MediaDetails details) {
        try {
            final String vids = Http.body(downloader, vidsUrl,
                    headers(activeBase + "/"));
            final Matcher iframe = IFRAME_SRC.matcher(vids);
            if (!iframe.find()) {
                return;
            }
            final String gateway = Urls.https(htmlText(iframe.group(1)));
            if (gateway == null) {
                return;
            }
            final Map<String, String> gatewayHeaders = headers(vidsUrl);
            final String player = Http.body(downloader, gateway, gatewayHeaders);
            final Matcher source = SOURCE_SRC.matcher(player);
            String file = source.find() ? htmlText(source.group(1)) : null;
            if (file == null) {
                final Matcher mp4 = MP4.matcher(player);
                file = mp4.find() ? htmlText(mp4.group()) : null;
            }
            final String url = Urls.https(file);
            if (url == null) {
                return;
            }
            final Map<String, String> streamHeaders = new LinkedHashMap<>();
            streamHeaders.put("Referer", Http.origin(gateway) + "/");
            streamHeaders.put("User-Agent", Http.CHROME_UA);
            final VideoStream video = MediaDetails.video(
                    "msd" + details.videoStreams.size(), url, quality + " · " + server,
                    streamHeaders, server);
            if (video != null) {
                details.videoStreams.add(video);
            }
        } catch (final Exception ignored) {
            // other servers and the download page remain available
        }
    }

    /**
     * The download page lists the same title in 1080p/720p/480p on MySeed's own file host.
     * That host uses an XFileSharing form: a single POST returns the final CDN file URL.
     */
    private void addDownloadQualities(final Downloader downloader, final String html,
                                      final String referer, final MediaDetails details) {
        final Set<String> seenUrls = new LinkedHashSet<>();
        for (final VideoStream stream : details.videoStreams) {
            seenUrls.add(stream.getContent());
        }
        final Matcher tabs = DOWNLOAD_TAB.matcher(html);
        while (tabs.find()) {
            final String quality = qualityLabel(tabs.group(1));
            final Matcher link = DOWNLOAD_LINK.matcher(tabs.group(2));
            if (!link.find()) {
                continue;
            }
            final String target = decodeDownloadLink(htmlText(link.group(1)));
            if (target == null || Urls.hostOf(target) == null
                    || !Urls.hostOf(target).contains("arabseed")) {
                continue;
            }
            try {
                final String file = xfsFile(downloader, target, referer);
                if (file == null || !seenUrls.add(file)) {
                    continue;
                }
                final Map<String, String> streamHeaders = new LinkedHashMap<>();
                streamHeaders.put("Referer", Http.origin(target) + "/");
                streamHeaders.put("User-Agent", Http.CHROME_UA);
                final VideoStream video = MediaDetails.video(
                        "msq" + details.videoStreams.size(), file, quality + " · تحميل",
                        streamHeaders, "MySeed");
                if (video != null) {
                    details.videoStreams.add(video);
                }
            } catch (final Exception ignored) {
                // one dead quality must not hide the others
            }
        }
    }

    private String xfsFile(final Downloader downloader, final String target,
                           final String referer) throws Exception {
        final String path = Urls.pathOf(target);
        final int slash = path.lastIndexOf('/');
        final String id = slash >= 0 ? path.substring(slash + 1) : path;
        if (id.isEmpty()) {
            return null;
        }
        final Map<String, String> form = new LinkedHashMap<>();
        form.put("op", "download2");
        form.put("id", id);
        form.put("rand", "");
        form.put("referer", referer);
        form.put("method_free", "Free Download");
        form.put("method_premium", "");
        final String html = Http.postForm(downloader, Http.origin(target) + "/" + id,
                form, headers(referer));
        final Matcher mp4 = MP4.matcher(html);
        return mp4.find() ? Urls.https(htmlText(mp4.group())) : null;
    }

    private static String decodeDownloadLink(final String link) {
        final int marker = link.indexOf("/l/");
        if (marker < 0) {
            return null;
        }
        final String encoded = link.substring(marker + 3);
        try {
            int pad = (4 - encoded.length() % 4) % 4;
            final StringBuilder padded = new StringBuilder(encoded);
            for (int i = 0; i < pad; i++) {
                padded.append('=');
            }
            final byte[] bytes = Base64.getUrlDecoder().decode(padded.toString());
            return Urls.https(new String(bytes, StandardCharsets.UTF_8));
        } catch (final Exception e) {
            return null;
        }
    }

    @Override
    public SeriesDetails series(final Downloader downloader, final String seriesId,
                                final String titleHint) throws Exception {
        final String pageUrl = Urls.https(seriesId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط المسلسل غير صالح.");
        }
        final Response first = Http.get(downloader, pageUrl, headers(activeBase + "/"));
        final String html = checked(first.responseBody(), "صفحة المسلسل في MySeed");
        final String finalPage = Http.finalUrl(first, pageUrl);
        rememberOrigin(finalPage);

        final SeriesDetails details = new SeriesDetails();
        details.uploader = displayName();
        details.title = seriesTitle(html, titleHint);
        details.poster = poster(html);
        details.description = description(html);
        if (Text.empty(details.poster)) {
            details.poster = firstImage(html);
        }

        final List<Season> seasons = seasons(html, finalPage);
        final Set<String> seenEpisodes = new LinkedHashSet<>();
        if (seasons.isEmpty()) {
            addEpisodes(details, jsonLdEpisodes(html), 1, seenEpisodes);
        } else {
            final int count = Math.min(seasons.size(), 40);
            final List<Callable<String>> tasks = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                final Season season = seasons.get(i);
                tasks.add(() -> {
                    try {
                        return Http.body(downloader, season.url, headers(activeBase + "/"));
                    } catch (final Exception e) {
                        return null;
                    }
                });
            }
            final List<String> pages = fetchAll(tasks);
            for (int i = 0; i < pages.size(); i++) {
                final String seasonHtml = pages.get(i);
                if (seasonHtml == null) {
                    continue;
                }
                final Season season = seasons.get(i);
                final int number = season.number > 0 ? season.number : i + 1;
                List<EpisodeJson> episodes = jsonLdEpisodes(seasonHtml);
                if (episodes.isEmpty()) {
                    episodes = episodeLinks(seasonHtml);
                }
                addEpisodes(details, episodes, number, seenEpisodes);
            }
            if (details.episodes.isEmpty()) {
                addEpisodes(details, jsonLdEpisodes(html), 1, seenEpisodes);
            }
        }

        if (details.episodes.isEmpty()) {
            throw new IllegalStateException("لم يتم العثور على حلقات لهذا المسلسل على MySeed.");
        }
        Collections.sort(details.episodes, (a, b) -> {
            if (a.season != b.season) {
                return Integer.compare(a.season, b.season);
            }
            return Integer.compare(a.episode, b.episode);
        });
        return details;
    }

    private static void addEpisodes(final SeriesDetails details,
                                    final List<EpisodeJson> episodes,
                                    final int seasonNumber,
                                    final Set<String> seenEpisodes) {
        int fallback = 1;
        for (final EpisodeJson episode : episodes) {
            final String url = Urls.https(episode.url);
            if (url == null || !seenEpisodes.add(url)) {
                continue;
            }
            final String name = episodeName(episode.name, fallback);
            int number = episode.position > 0 ? episode.position : firstNumber(episode.name);
            if (number <= 0) {
                number = fallback;
            }
            details.episodes.add(new EpisodeRef(url, url, name, null, seasonNumber, number, 0));
            fallback++;
        }
    }

    private static List<Season> seasons(final String html, final String pageUrl) {
        final List<Season> seasons = new ArrayList<>();
        final Set<String> seen = new LinkedHashSet<>();
        final Matcher matcher = SELARY.matcher(html);
        while (matcher.find()) {
            final String url = Urls.https(htmlText(matcher.group(1)));
            final String text = htmlText(matcher.group(2));
            if (url == null || url.equals(pageUrl) || !seen.add(url)) {
                continue;
            }
            if (!sameSeries(pageUrl, url)) {
                continue;
            }
            if (!SEASON_MARKER.matcher(text).find()
                    && !url.toLowerCase(Locale.ROOT).contains("season")
                    && !text.contains("الموسم")) {
                continue;
            }
            seasons.add(new Season(url, seasonNumber(text, 0)));
        }
        return seasons;
    }

    /**
     * Root pages also advertise unrelated shows ("مسلسلات مشابهة"). Their links often
     * mention a season in the synopsis, so a keyword test alone pulls in foreign episodes.
     * Compare the URL slugs instead, using the Latin part of the name when present.
     */
    private static boolean sameSeries(final String rootUrl, final String candidateUrl) {
        final String rootSlug = seriesSlug(rootUrl);
        final String candidateSlug = seriesSlug(candidateUrl);
        if (rootSlug.isEmpty() || candidateSlug.isEmpty()) {
            return true;
        }
        final String rootKey = latinKey(rootSlug);
        if (!rootKey.isEmpty()) {
            return latinKey(candidateSlug).contains(rootKey);
        }
        for (final String token : arabicTokens(rootSlug)) {
            if (candidateSlug.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static String seriesSlug(final String url) {
        String path = Urls.decode(Urls.pathOf(url));
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        final int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static String latinKey(final String slug) {
        final String ascii = slug.replaceAll("[^A-Za-z0-9\\-]", "-");
        final List<String> parts = new ArrayList<>();
        for (final String part : ascii.split("-")) {
            if (part.length() >= 2 || part.matches("\\d+")) {
                parts.add(part.toLowerCase(Locale.ROOT));
            }
        }
        return String.join("-", parts);
    }

    private static List<String> arabicTokens(final String slug) {
        final List<String> tokens = new ArrayList<>();
        for (final String token : slug.split("-")) {
            if (token.length() < 4) {
                continue;
            }
            if (token.equals("مسلسل") || token.equals("مشاهدة")
                    || token.contains("مترجم") || token.contains("مدبلج")
                    || token.contains("الموسم")) {
                continue;
            }
            tokens.add(token);
        }
        return tokens;
    }

    private static List<EpisodeJson> jsonLdEpisodes(final String html) {
        final List<EpisodeJson> episodes = new ArrayList<>();
        final Matcher matcher = LD_JSON.matcher(html);
        while (matcher.find()) {
            final String json = matcher.group(1).trim();
            Object parsed = null;
            try {
                parsed = JsonParser.object().from(json);
            } catch (final Exception ignored) {
                try {
                    parsed = JsonParser.array().from(json);
                } catch (final Exception ignoredAgain) {
                    // malformed block: keep looking
                }
            }
            if (parsed != null) {
                collectJsonLd(parsed, episodes);
            }
        }
        return episodes;
    }

    private static void collectJsonLd(final Object node, final List<EpisodeJson> out) {
        if (node instanceof JsonObject) {
            final JsonObject object = (JsonObject) node;
            final JsonArray items = object.getArray("itemListElement");
            if (items != null) {
                for (int i = 0; i < items.size(); i++) {
                    final Object raw = items.get(i);
                    if (!(raw instanceof JsonObject)) {
                        continue;
                    }
                    final JsonObject item = (JsonObject) raw;
                    final String url = item.getString("url", "");
                    final String name = item.getString("name", "");
                    if (url.isEmpty() || name.isEmpty()) {
                        continue;
                    }
                    out.add(new EpisodeJson(url, name, item.getInt("position", out.size() + 1)));
                }
            }
            for (final Map.Entry<String, Object> entry : object.entrySet()) {
                if (!"itemListElement".equals(entry.getKey())) {
                    collectJsonLd(entry.getValue(), out);
                }
            }
        } else if (node instanceof JsonArray) {
            final JsonArray array = (JsonArray) node;
            for (int i = 0; i < array.size(); i++) {
                collectJsonLd(array.get(i), out);
            }
        }
    }

    /** Fallback for season pages without JSON-LD: normal title/URL pairs. */
    private static List<EpisodeJson> episodeLinks(final String html) {
        final List<EpisodeJson> episodes = new ArrayList<>();
        final Matcher matcher = Pattern.compile(
                "<a[^>]*href=\"(https?://[^\"]+)\"[^>]*>(.*?)</a>",
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(html);
        while (matcher.find()) {
            final String url = htmlText(matcher.group(1));
            final String name = htmlText(matcher.group(2));
            if (url.contains("/selary/") || name.isEmpty()) {
                continue;
            }
            if (Pattern.compile("الحلقة|Episode", Pattern.CASE_INSENSITIVE).matcher(name).find()) {
                episodes.add(new EpisodeJson(url, name, episodes.size() + 1));
            }
        }
        return episodes;
    }

    private static List<String> fetchAll(final List<Callable<String>> tasks) {
        final List<String> pages = new ArrayList<>();
        if (tasks.isEmpty()) {
            return pages;
        }
        final ExecutorService pool = Executors.newFixedThreadPool(
                Math.min(4, tasks.size()), runnable -> {
                    final Thread thread = new Thread(runnable, "myseed-season");
                    thread.setDaemon(true);
                    return thread;
                });
        try {
            final List<Future<String>> futures = pool.invokeAll(tasks, 40, TimeUnit.SECONDS);
            for (final Future<String> future : futures) {
                try {
                    pages.add(future.isCancelled() ? null : future.get());
                } catch (final Exception e) {
                    pages.add(null);
                }
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        return pages;
    }

    // ------------------------------------------------------------------
    // HTML helpers
    // ------------------------------------------------------------------

    private List<Block> parseBlocks(final String html) {
        final List<Block> blocks = new ArrayList<>();
        final Matcher matcher = ANCHOR.matcher(html);
        while (matcher.find()) {
            final String attributes = matcher.group(1);
            if (!attributes.toLowerCase(Locale.ROOT).contains("movie__block")) {
                continue;
            }
            final Block block = new Block();
            block.url = Urls.https(attr(attributes, "href"));
            block.title = htmlText(attr(attributes, "title"));
            final String inner = matcher.group(2);
            if (block.title.isEmpty()) {
                final Matcher h3 = H3.matcher(inner);
                block.title = h3.find() ? htmlText(h3.group(1)) : "";
            }
            if (block.url == null || block.title.isEmpty()) {
                continue;
            }
            final Matcher poster = DATA_SRC.matcher(inner);
            block.poster = poster.find() ? Urls.https(htmlText(poster.group(1))) : null;
            final Matcher category = CATEGORY.matcher(inner);
            block.category = category.find() ? htmlText(category.group(1)) : "";
            block.episode = attributes.toLowerCase(Locale.ROOT).contains("is__episode")
                    || block.title.contains("الحلقة");
            blocks.add(block);
        }
        return blocks;
    }

    private static boolean isSeries(final Block block) {
        return block.episode || block.title.contains("مسلسل")
                || block.category.contains("مسلسل") || block.category.contains("كرتون");
    }

    /** Music clips and song pages are not playable movies, drop them from the results. */
    private static boolean isAudio(final Block block) {
        final String title = block.title;
        final String url = block.url == null ? "" : block.url.toLowerCase(Locale.ROOT);
        return title.contains("اغنية") || title.contains("أغنية")
                || title.contains("اغنيه") || title.contains("أغنيه")
                || title.contains("mp3") || url.contains("mp3")
                || block.category.contains("اغاني") || block.category.contains("أغاني");
    }

    private static String seriesKey(final String title) {
        final String flavor = Wp.flavorKey(title);
        final String base = Wp.stripFlavor(title).contains("مترجم")
                || Wp.dubbed(title) ? Wp.stripFlavor(title) : title;
        return Text.clean(EPISODE_MARKER.matcher(base).replaceAll(" "))
                .toLowerCase(Locale.ROOT) + flavor
                + (base.contains("مترجم") ? "|sub" : "");
    }

    private static String movieKey(final String title) {
        return movieDisplayTitle(title).toLowerCase(Locale.ROOT);
    }

    private static String seriesDisplayTitle(final String raw) {
        String value = htmlText(raw);
        final boolean dubbed = value.contains("مدبلج");
        value = value.replaceFirst("^مشاهدة\\s+", "");
        value = EPISODE_MARKER.matcher(value).replaceAll(" ").replaceAll("\\s+", " ").trim();
        value = value.replaceFirst("^(?:مسلسل|حلقات)\\s+", "");
        value = cleanName(value);
        return dubbed && !value.contains("مدبلج") ? value + " مدبلج" : value;
    }

    private static String movieDisplayTitle(final String raw) {
        String value = htmlText(raw);
        value = value.replaceFirst("^مشاهدة\\s+", "");
        value = value.replaceFirst("^(?:فيلم|مشاهدة فيلم)\\s+", "");
        // Subtitled is the default, so drop "مترجم"; keep "مدبلج" because it is a
        // different release and the viewer must be able to tell the two apart.
        value = value.replaceFirst("\\s+مترجم(?:ة)?\\s*$", "");
        value = value.replaceFirst("\\s+(?:اون\\s*لاين|أون\\s*لاين).*$", "");
        return cleanName(value);
    }

    /** Episode pages carry the full "series + season + episode" title; trim it to the episode. */
    private static String episodeDisplayTitle(final String raw) {
        String value = htmlText(raw);
        value = value.replaceFirst("^مشاهدة\\s+", "");
        value = value.replaceFirst("^(?:مسلسل|حلقات)\\s+", "");
        value = SEASON_MARKER.matcher(value).replaceAll(" ").replaceAll("\\s+", " ").trim();
        value = value.replaceFirst("\\s+(?:مترجم(?:ة)?|مدبلج(?:ة)?|اون\\s*لاين|أون\\s*لاين).*$", "");
        value = value.replaceFirst("(الحلقة\\s*\\d+).*$", "$1");
        return cleanName(value);
    }

    private static String cleanName(final String raw) {
        String value = Text.clean(raw);
        while (value.startsWith("مشاهدة ")) {
            value = value.substring("مشاهدة ".length()).trim();
        }
        return value;
    }

    private static String title(final String html, final String hint) {
        final Matcher h1 = H1.matcher(html);
        if (h1.find()) {
            final String value = cleanName(htmlText(h1.group(1)));
            if (!value.isEmpty()) {
                return value;
            }
        }
        return Text.empty(hint) ? "MySeed" : cleanName(hint);
    }

    private static String seriesTitle(final String html, final String hint) {
        final String value = title(html, hint);
        final boolean dubbed = value.contains("مدبلج");
        String cleaned = value.replaceFirst("^(?:مسلسل|حلقات|مشاهدة)\\s+", "");
        cleaned = SEASON_MARKER.matcher(cleaned).replaceAll(" ")
                .replaceAll("\\s+", " ").trim();
        cleaned = cleaned.replaceFirst("\\s+(?:مترجم(?:ة)?|مدبلج(?:ة)?).*$", "").trim();
        cleaned = cleanName(cleaned);
        if (cleaned.isEmpty()) {
            cleaned = value;
        }
        return dubbed && !cleaned.contains("مدبلج") ? cleaned + " مدبلج" : cleaned;
    }

    private static String description(final String html) {
        final Matcher matcher = META_DESCRIPTION.matcher(html);
        if (!matcher.find()) {
            return "";
        }
        String value = Text.clean(htmlText(matcher.group(1)));
        final int promo = value.indexOf(" على ماي سيد");
        if (promo > 0) {
            value = value.substring(0, promo).trim();
        }
        return value;
    }

    private static String poster(final String html) {
        final Matcher matcher = OG_IMAGE.matcher(html);
        return matcher.find() ? Urls.https(htmlText(matcher.group(1))) : null;
    }

    private static String firstImage(final String html) {
        final Matcher matcher = DATA_SRC.matcher(html);
        return matcher.find() ? Urls.https(htmlText(matcher.group(1))) : null;
    }

    private static String titleTag(final String html) {
        final Matcher matcher = TITLE_TAG.matcher(html);
        return matcher.find() ? htmlText(matcher.group(1)) : "";
    }

    private static String watchUrl(final String pageUrl) {
        return trimSlash(pageUrl) + "/watch/";
    }

    private static String downloadUrl(final String pageUrl) {
        return trimSlash(pageUrl) + "/download/";
    }

    private static String trimSlash(final String value) {
        String out = value == null ? "" : value.trim();
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    private static String absolute(final String link, final String base) {
        if (link == null) {
            return null;
        }
        if (link.startsWith("//")) {
            return "https:" + link;
        }
        if (link.startsWith("/")) {
            return Http.origin(base) + link;
        }
        return link;
    }

    private static String decodeEmbed(final String link) {
        if (link == null) {
            return null;
        }
        final int marker = link.indexOf("/vid/?id=");
        if (marker < 0) {
            return Urls.https(link);
        }
        final String encoded = link.substring(marker + "/vid/?id=".length());
        try {
            int pad = (4 - encoded.length() % 4) % 4;
            final StringBuilder padded = new StringBuilder(encoded);
            for (int i = 0; i < pad; i++) {
                padded.append('=');
            }
            final String decoded = new String(
                    Base64.getUrlDecoder().decode(padded.toString()), StandardCharsets.UTF_8);
            return Urls.https(decoded);
        } catch (final Exception e) {
            return null;
        }
    }

    private static String attr(final String attributes, final String name) {
        if (attributes == null) {
            return null;
        }
        final Matcher matcher = Pattern.compile(name + "=\"([^\"]*)\"",
                Pattern.CASE_INSENSITIVE).matcher(attributes);
        return matcher.find() ? htmlText(matcher.group(1)) : null;
    }

    private static String qualityLabel(final String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "Auto";
        }
        final String value = raw.trim();
        return value.matches("\\d+") ? value + "p" : value;
    }

    private static String episodeName(final String raw, final int fallback) {
        final String value = htmlText(raw);
        final Matcher number = Pattern.compile("الحلقة\\s*\\S+").matcher(value);
        if (number.find()) {
            return Text.clean(number.group());
        }
        final String cleaned = Text.clean(EPISODE_MARKER.matcher(value).replaceAll(" "));
        return cleaned.isEmpty() ? "الحلقة " + fallback : cleaned;
    }

    private static int seasonNumber(final String text, final int fallback) {
        // Only look right after "الموسم": show names such as "9-1-1" and years in a
        // synopsis contain digits that must not be mistaken for a season number.
        final int marker = text == null ? -1 : text.indexOf("الموسم");
        final String scope = marker >= 0
                ? text.substring(marker + "الموسم".length()) : text;
        if (scope != null) {
            final Matcher digits = Pattern.compile("^\\s*(?:ال)?(\\d{1,2})(?!\\d)")
                    .matcher(scope);
            if (digits.find()) {
                try {
                    return Integer.parseInt(digits.group(1));
                } catch (final NumberFormatException ignored) {
                    // fall through to the ordinal words
                }
            }
        }
        for (int i = 0; i < ARABIC_SEASONS.length; i++) {
            for (final String alias : ARABIC_SEASONS[i]) {
                if (scope != null && scope.contains(alias)) {
                    return i + 1;
                }
            }
        }
        if (text != null) {
            final Matcher season = Pattern.compile("(?i)\\bS(\\d{1,2})\\b").matcher(text);
            if (season.find()) {
                try {
                    return Integer.parseInt(season.group(1));
                } catch (final NumberFormatException ignored) {
                    // keep the fallback
                }
            }
        }
        return fallback;
    }

    private static int firstNumber(final String text) {
        final Matcher matcher = Pattern.compile("\\d+").matcher(text == null ? "" : text);
        if (!matcher.find()) {
            return 0;
        }
        try {
            return Integer.parseInt(matcher.group());
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    private static String yearOf(final String value) {
        final Matcher matcher = YEAR.matcher(value == null ? "" : value);
        return matcher.find() ? matcher.group(1) : "";
    }

    private Map<String, String> headers(final String referer) {
        final Map<String, String> headers = new HashMap<>();
        headers.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        headers.put("Accept-Language", "ar-EG,ar;q=0.9,en-US;q=0.8,en;q=0.7");
        headers.put("Referer", referer);
        return headers;
    }

    private void rememberOrigin(final String url) {
        final String origin = Http.origin(url);
        if (!origin.isEmpty()) {
            activeBase = origin;
        }
    }

    private static String checked(final String html, final String what) {
        if (html == null || html.trim().isEmpty()) {
            throw new IllegalStateException("لم تُرجع " + what + " أي محتوى.");
        }
        final String lower = html.toLowerCase(Locale.ROOT);
        if (lower.contains("just a moment") || lower.contains("cf-challenge")) {
            throw new IllegalStateException(
                    "MySeed يحظر الطلب بفحص أمني حاليًا. حاول لاحقًا.");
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
                    .replace("&#039;", "'").replace("&#39;", "'")
                    .replace("&apos;", "'").replace("&lt;", "<")
                    .replace("&gt;", ">").replace("&nbsp;", " ");
        }
        value = value.replaceAll("<[^>]+>", " ");
        return Text.clean(value);
    }

    private static String firstNonEmpty(final String... values) {
        for (final String value : values) {
            if (!Text.empty(value)) {
                return value.trim();
            }
        }
        return "";
    }

    private static final class Block {
        String url;
        String title = "";
        String category = "";
        String poster;
        boolean episode;
    }

    private static final class Season {
        final String url;
        final int number;

        Season(final String url, final int number) {
            this.url = url;
            this.number = number;
        }
    }

    private static final class EpisodeJson {
        final String url;
        final String name;
        final int position;

        EpisodeJson(final String url, final String name, final int position) {
            this.url = url;
            this.name = name;
            this.position = position;
        }
    }
}
