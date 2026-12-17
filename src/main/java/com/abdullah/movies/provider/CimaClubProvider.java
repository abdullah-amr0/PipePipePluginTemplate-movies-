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

import java.util.ArrayList;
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
 * CimaClub: an Arabic catalogue of movies and series.
 *
 * <p>Search results are ordinary posts; series episodes point to a season page and a JSON-LD
 * block names the main series page, which is what the plugin turns into a playlist. Playback
 * goes through the {@code /watch} page, whose server list holds Doodstream and Mixdrop
 * embeds that {@link Resolvers} turns into direct files.</p>
 */
public final class CimaClubProvider implements Provider {

    public static final String ID = "cimaclub";
    public static final String DEFAULT_BASE = "https://w.cimacub.com";

    private static final Pattern BLOCK_START =
            Pattern.compile("<div class=\"Small--Box\">", Pattern.CASE_INSENSITIVE);
    private static final Pattern HREF =
            Pattern.compile("<a[^>]*href=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern INNER_TITLE = Pattern.compile(
            "<inner--title[^>]*>\\s*<h2[^>]*>(.*?)</h2>", Pattern.DOTALL
                    | Pattern.CASE_INSENSITIVE);
    private static final Pattern CATEGORY =
            Pattern.compile("class=\"category\"[^>]*>(.*?)</li>", Pattern.DOTALL
                    | Pattern.CASE_INSENSITIVE);
    private static final Pattern DATA_SRC =
            Pattern.compile("data-src(?:cs)?=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern EPISODE_LINK = Pattern.compile(
            "<a[^>]*href=\"([^\"]+)\"" + "[^>]*title=\"([^\"]*)\"[^>]*>(.*?)</a>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern EP_NUMBER =
            Pattern.compile("class=\"epnum\"[^>]*>(.*?)</div>", Pattern.DOTALL
                    | Pattern.CASE_INSENSITIVE);
    private static final Pattern LD_JSON = Pattern.compile(
            "<script type=\"application/ld\\+json\">(.*?)</script>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE_TAG = Pattern.compile(
            "<title[^>]*>(.*?)</title>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern META_IMAGE = Pattern.compile(
            "<meta[^>]*property=\"og:image\"[^>]*content=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern META_DESCRIPTION = Pattern.compile(
            "<meta[^>]*name=\"description\"[^>]*content=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern WATCH_EMBED =
            Pattern.compile("data-watch=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern YEAR = Pattern.compile("\\b(19\\d{2}|20\\d{2})\\b");
    private static final Pattern SERIES_GROUP = Pattern.compile(
            "الحلقة\\s*\\d+|الموسم\\s+\\S+|مترجم(?:ة)?|مدبلج(?:ة)?|اون\\s*لاين|أون\\s*لاين|كامل",
            Pattern.CASE_INSENSITIVE);

    private final String baseUrl;

    public CimaClubProvider(final String baseUrl) {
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
        return "CimaClub";
    }

    @Override
    public List<MediaItem> search(final Downloader downloader, final String query) throws Exception {
        // A dubbed copy is often published as its own CimaClub page. Search for it in
        // parallel with the normal query so both editions are listed without doubling
        // the response time.
        final String lower = query == null ? "" : query.toLowerCase(Locale.ROOT);
        final boolean wantDubbed = !lower.contains("مدبلج") && !lower.contains("dubbed");
        final Future<List<Block>> baseFuture = Parallel.submit(
                () -> searchBlocks(downloader, query));
        final Future<List<Block>> dubbedFuture = wantDubbed ? Parallel.submit(() -> {
            final List<Block> extra = new ArrayList<>();
            for (final Block block : searchBlocks(downloader, query + " مدبلج")) {
                // The site treats the extra word loosely and can return every dubbed
                // title, so keep only the dubbed copies of what was actually searched.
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
            final MediaItem item = seriesItemFromBlock(block);
            if (item != null) {
                items.add(item);
            }
        }
        return items;
    }

    /**
     * Builds the series result straight from the search card. The episode URL already
     * contains the full episode list and a link to the series page, so fetching the page
     * during search only made search slow for no benefit.
     */
    private MediaItem seriesItemFromBlock(final Block block) {
        if (block.url == null || Urls.https(block.url) == null) {
            return null;
        }
        String title = Wp.showTitle(block.title);
        if (title.isEmpty()) {
            title = cleanName(SERIES_GROUP.matcher(block.title).replaceAll(" "));
        }
        if (title.isEmpty()) {
            return null;
        }
        if (Wp.dubbed(block.title) && !Wp.dubbed(title)) {
            final String flavor = Wp.flavorKey(block.title);
            final int dash = flavor.indexOf('-');
            title = dash > 0
                    ? title + " مدبلج " + flavor.substring(dash + 1)
                    : title + " مدبلج";
        }
        return new MediaItem(id(), Urls.https(block.url), Text.clean(title),
                Urls.https(block.poster), yearOf(title), MediaItem.SERIES, null);
    }

    private List<Block> searchBlocks(final Downloader downloader, final String query)
            throws Exception {
        return parseBlocks(checked(Http.body(downloader,
                baseUrl + "/?s=" + Urls.encode(query), headers(null)),
                "صفحة البحث في CimaClub"));
    }

    /**
     * True when the candidate title shares a meaningful word with the query. Used to drop the
     * unrelated dubbed titles CimaClub adds when the query is suffixed with "مدبلج".
     */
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
                    final Thread thread = new Thread(runnable, "cimaclub-search");
                    thread.setDaemon(true);
                    return thread;
                });
        try {
            final List<Future<MediaItem>> futures = pool.invokeAll(tasks, 8, TimeUnit.SECONDS);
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
            final String html = checked(Http.body(downloader, block.url, headers(null)),
                    "صفحة CimaClub");
            final JsonObject ld = findLd(html, "TVSeries");
            String seriesUrl = null;
            String title = null;
            String poster = null;
            if (ld != null) {
                final JsonArray season = ld.getArray("season");
                if (season != null && !season.isEmpty() && season.get(0) instanceof JsonObject) {
                    final JsonObject first = (JsonObject) season.get(0);
                    seriesUrl = first.getString("url", "");
                    title = first.getString("name", "");
                }
                poster = ld.getString("thumbnailUrl", "");
            }
            if (Text.empty(seriesUrl)) {
                seriesUrl = firstSeriesLink(html);
            }
            if (Urls.https(seriesUrl) == null) {
                return null;
            }
            if (Text.empty(title)) {
                title = Text.clean(block.title);
            }
            if (Text.empty(poster)) {
                poster = firstImage(html);
            }
            final MediaItem item = new MediaItem(id(), Urls.https(seriesUrl), Text.clean(title),
                    Urls.https(poster), yearOf(title), MediaItem.SERIES, null);
            return item;
        } catch (final Exception e) {
            return null;
        }
    }

    private MediaItem movieItem(final Block block) {
        String title = cleanName(block.title);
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
            throw new IllegalArgumentException("Invalid CimaClub item");
        }
        final Response pageResponse = Http.get(downloader, pageUrl, headers(null));
        if (pageResponse.responseCode() < 200 || pageResponse.responseCode() >= 300) {
            throw new IllegalStateException("تعذّر فتح صفحة العنصر على CimaClub (HTTP "
                    + pageResponse.responseCode() + ").");
        }
        final String page = checked(pageResponse.responseBody(), "صفحة CimaClub");
        final String finalPage = Http.finalUrl(pageResponse, pageUrl);

        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();
        final JsonObject movie = findLd(page, "Movie");
        final JsonObject video = findLd(page, "VideoObject");
        final JsonObject tv = findLd(page, "TVSeries");
        final JsonObject meta = movie != null ? movie : (video != null ? video : tv);
        details.title = cleanName(firstNonEmpty(
                meta == null ? "" : Text.clean(meta.getString("name", "")),
                hintTitle(page, titleHint)));
        details.description = cleanDescription(meta == null ? ""
                : meta.getString("description", ""));
        if (details.description.length() > 500) {
            details.description = details.description.substring(0, 500).trim();
        }
        details.poster = meta == null ? null : Urls.https(meta.getString("thumbnailUrl", ""));
        if (details.poster == null) {
            details.poster = Urls.https(firstImage(page));
        }

        final String watchUrl = watchUrl(finalPage);
        String watch = page;
        if (!page.contains("data-watch=")) {
            try {
                watch = checked(Http.body(downloader, watchUrl, headers(finalPage)),
                        "صفحة المشاهدة على CimaClub");
            } catch (final Exception e) {
                throw new IllegalStateException("CimaClub لا يقدّم هذا العنصر حاليًا.");
            }
        }

        final List<String> embeds = new ArrayList<>();
        final Matcher embedMatcher = WATCH_EMBED.matcher(watch);
        while (embedMatcher.find()) {
            final String embed = Urls.https(htmlText(embedMatcher.group(1)));
            if (embed != null && Resolvers.supported(embed)) {
                embeds.add(embed);
            }
        }
        if (embeds.isEmpty()) {
            throw new IllegalStateException(
                    "لا يوجد سيرفر مدعوم لهذا العنصر. جرّب عنوانًا آخر.");
        }

        final List<String> ordered = new ArrayList<>(new LinkedHashSet<>(embeds));
        Collections.sort(ordered, (a, b) -> Boolean.compare(isMixdrop(b), isMixdrop(a)));
        final List<ResolvedStream> resolved = Resolvers.resolve(downloader, ordered, 8);
        final Set<String> seenUrls = new LinkedHashSet<>();
        for (final ResolvedStream stream : resolved) {
            if (stream.url == null || !seenUrls.add(stream.url)) {
                continue;
            }
            if (HlsExposure.looksLikeHls(stream.url)) {
                if (!HlsExposure.expose(downloader, stream.url, stream.headers,
                        stream.server, details) && Text.empty(details.hlsUrl)) {
                    details.hlsUrl = stream.url;
                    details.manifestHeaders = stream.headers;
                }
            } else {
                // Keep every working server, not just one per resolution: two hosts can
                // provide the same quality but only one of them may still be alive.
                final String quality = Text.empty(stream.quality) ? "Auto" : stream.quality;
                final String label = Text.empty(stream.server)
                        ? quality : quality + " · " + stream.server;
                final VideoStream videoStream = MediaDetails.video(
                        "cc" + details.videoStreams.size(), stream.url, label,
                        stream.headers, stream.server);
                if (videoStream != null) {
                    details.videoStreams.add(videoStream);
                }
            }
        }
        if (details.videoStreams.isEmpty() && Text.empty(details.hlsUrl)) {
            throw new IllegalStateException(
                    "لم تُرجع السيرفرات المتاحة ملفًا قابلًا للتشغيل. حاول لاحقًا.");
        }
        return details;
    }

    @Override
    public SeriesDetails series(final Downloader downloader, final String seriesId,
                                final String titleHint) throws Exception {
        final String pageUrl = Urls.https(seriesId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("Invalid CimaClub series");
        }
        final String root = checked(Http.body(downloader, pageUrl, headers(null)),
                "صفحة المسلسل على CimaClub");
        final SeriesDetails details = new SeriesDetails();
        details.title = firstNonEmpty(cleanTitleTag(root), titleHint);
        details.description = metaDescription(root);
        details.uploader = displayName();
        details.poster = Urls.https(firstImage(root));
        if (details.poster == null) {
            details.poster = Urls.https(firstSeasonPoster(root));
        }

        final List<Season> seasons = seasons(root);
        final Set<String> seenEpisodes = new LinkedHashSet<>();
        if (seasons.isEmpty()) {
            addEpisodes(details, root, 1, seenEpisodes);
        } else {
            // Fetch the season pages in parallel: a long show can have ten of them.
            final int count = Math.min(seasons.size(), 40);
            final List<Callable<String>> tasks = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                final Season season = seasons.get(i);
                tasks.add(() -> {
                    try {
                        return Http.body(downloader, season.url, headers(null));
                    } catch (final Exception e) {
                        return null;
                    }
                });
            }
            final List<String> pages = fetchAll(tasks);
            for (int i = 0; i < pages.size(); i++) {
                final String html = pages.get(i);
                if (html == null) {
                    continue;
                }
                final Season season = seasons.get(i);
                addEpisodes(details, html, season.number > 0 ? season.number : i + 1,
                        seenEpisodes);
            }
        }

        if (details.episodes.isEmpty()) {
            throw new IllegalStateException(
                    "لم يتم العثور على حلقات لهذا المسلسل. جرّب عنوانًا آخر.");
        }

        Collections.sort(details.episodes, (a, b) -> {
            if (a.season != b.season) {
                return Integer.compare(a.season, b.season);
            }
            return Integer.compare(a.episode, b.episode);
        });
        return details;
    }

    // ------------------------------------------------------------------
    // HTML parsing
    // ------------------------------------------------------------------

    private List<Block> parseBlocks(final String html) {
        final List<Block> blocks = new ArrayList<>();
        final List<Integer> starts = new ArrayList<>();
        final Matcher matcher = BLOCK_START.matcher(html);
        while (matcher.find()) {
            starts.add(matcher.start());
        }
        for (int i = 0; i < starts.size(); i++) {
            final int start = starts.get(i);
            final int end = i + 1 < starts.size() ? starts.get(i + 1) : html.length();
            final String chunk = html.substring(start, end);
            final Block block = new Block();
            final Matcher href = HREF.matcher(chunk);
            if (!href.find()) {
                continue;
            }
            block.url = htmlText(href.group(1));
            final Matcher title = INNER_TITLE.matcher(chunk);
            if (title.find()) {
                block.title = htmlText(title.group(1));
            }
            if (block.title.isEmpty()) {
                continue;
            }
            final Matcher category = CATEGORY.matcher(chunk);
            if (category.find()) {
                block.category = htmlText(category.group(1));
            }
            final Matcher image = DATA_SRC.matcher(chunk);
            if (image.find()) {
                block.poster = htmlText(image.group(1));
            }
            blocks.add(block);
        }
        return blocks;
    }

    private static boolean isSeries(final Block block) {
        final String title = block.title;
        return title.contains("مسلسل") || title.contains("الحلقة")
                || title.contains("الموسم") || block.category.contains("مسلسل")
                || block.category.contains("انمي") || block.category.contains("أنمي");
    }

    private static String seriesKey(final String title) {
        // Keep dubbed and subtitled releases of the same show apart, and keep different
        // dubbing languages (مدبلج مصري / خليجي ...) separate too.
        final String flavor = Wp.flavorKey(title);
        final String stripped = Wp.stripFlavor(title);
        final String source = stripped.contains("مترجم") ? stripped : title;
        String value = SERIES_GROUP.matcher(source).replaceAll(" ");
        value = Text.clean(value);
        return value.toLowerCase(Locale.ROOT) + flavor
                + (source.contains("مترجم") ? "|sub" : "");
    }

    private static String movieKey(final String title) {
        String value = title;
        if (value.startsWith("مشاهدة ")) {
            value = value.substring("مشاهدة ".length());
        }
        return Text.clean(value).toLowerCase(Locale.ROOT);
    }

    private void addEpisodes(final SeriesDetails details, final String html,
                             final int seasonNumber, final Set<String> seenEpisodes) {
        final String section = section(html, "allepcont");
        if (section == null) {
            return;
        }
        final Matcher matcher = EPISODE_LINK.matcher(section);
        int position = 0;
        while (matcher.find()) {
            position++;
            final String url = Urls.https(htmlText(matcher.group(1)));
            final String title = htmlText(matcher.group(2));
            final String inner = matcher.group(3);
            if (url == null || !seenEpisodes.add(url)) {
                continue;
            }
            int number = episodeNumber(inner);
            if (number <= 0) {
                number = position;
            }
            final String name = firstNonEmpty(title, innerTitle(inner), "Episode " + number);
            final Matcher poster = DATA_SRC.matcher(inner);
            details.episodes.add(new EpisodeRef(url, url, Text.clean(name),
                    poster.find() ? Urls.https(htmlText(poster.group(1))) : null,
                    seasonNumber, number, 0));
        }
    }

    /** Runs the season page requests in parallel and returns the bodies in the same order. */
    private static List<String> fetchAll(final List<Callable<String>> tasks) {
        final List<String> pages = new ArrayList<>();
        if (tasks.isEmpty()) {
            return pages;
        }
        final ExecutorService pool = Executors.newFixedThreadPool(
                Math.min(4, tasks.size()), runnable -> {
                    final Thread thread = new Thread(runnable, "cimaclub-season");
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

    private List<Season> seasons(final String html) {
        final String section = section(html, "otherser");
        final List<Season> seasons = new ArrayList<>();
        if (section == null) {
            return seasons;
        }
        final Matcher matcher = EPISODE_LINK.matcher(section);
        while (matcher.find()) {
            final String url = Urls.https(htmlText(matcher.group(1)));
            if (url == null || url.contains("/series/") == false) {
                continue;
            }
            final String inner = matcher.group(3);
            final int number = seasonNumber(inner);
            seasons.add(new Season(url, number));
        }
        return seasons;
    }

    private static String section(final String html, final String className) {
        final int start = html.indexOf("class=\"" + className);
        if (start < 0) {
            return null;
        }
        int sectionStart = html.lastIndexOf("<section", start);
        if (sectionStart < 0) {
            sectionStart = start;
        }
        final int end = html.indexOf("</section>", start);
        return html.substring(sectionStart, end < 0 ? html.length() : end);
    }

    private static String firstSeriesLink(final String html) {
        final Matcher matcher = Pattern.compile("href=\"(https?://[^\"]*/series/[^\"]+)\"",
                Pattern.CASE_INSENSITIVE).matcher(html);
        return matcher.find() ? htmlText(matcher.group(1)) : null;
    }

    private static String firstImage(final String html) {
        final Matcher image = META_IMAGE.matcher(html);
        if (image.find()) {
            return htmlText(image.group(1));
        }
        final Matcher src = DATA_SRC.matcher(html);
        return src.find() ? htmlText(src.group(1)) : null;
    }

    private static String firstSeasonPoster(final String html) {
        final String section = section(html, "otherser");
        if (section == null) {
            return null;
        }
        final Matcher poster = DATA_SRC.matcher(section);
        return poster.find() ? htmlText(poster.group(1)) : null;
    }

    private static String metaDescription(final String html) {
        final Matcher matcher = META_DESCRIPTION.matcher(html);
        return matcher.find() ? Text.clean(htmlText(matcher.group(1))) : "";
    }

    private static String cleanTitleTag(final String html) {
        final Matcher matcher = TITLE_TAG.matcher(html);
        if (!matcher.find()) {
            return "";
        }
        String title = Text.clean(htmlText(matcher.group(1)));
        final int bar = title.indexOf('|');
        if (bar > 0) {
            title = title.substring(0, bar).trim();
        }
        final int dash = title.lastIndexOf(" - ");
        if (dash > 0) {
            title = title.substring(0, dash).trim();
        }
        return title;
    }

    private static String hintTitle(final String html, final String hint) {
        if (!Text.empty(hint)) {
            return hint;
        }
        return cleanTitleTag(html);
    }

    private static JsonObject findLd(final String html, final String type) {
        final Matcher matcher = LD_JSON.matcher(html);
        while (matcher.find()) {
            try {
                final JsonObject object = JsonParser.object().from(matcher.group(1));
                if (type.equalsIgnoreCase(object.getString("@type", ""))) {
                    return object;
                }
            } catch (final Exception ignored) {
                // malformed block: keep looking
            }
        }
        return null;
    }

    private static int episodeNumber(final String html) {
        final Matcher matcher = EP_NUMBER.matcher(html);
        if (!matcher.find()) {
            return 0;
        }
        final String text = htmlText(matcher.group(1));
        final Matcher digits = Pattern.compile("\\d+").matcher(text);
        if (digits.find()) {
            try {
                return Integer.parseInt(digits.group());
            } catch (final NumberFormatException ignored) {
                return 0;
            }
        }
        return arabicNumber(text);
    }

    private static int seasonNumber(final String html) {
        final Matcher matcher = EP_NUMBER.matcher(html);
        if (!matcher.find()) {
            return 0;
        }
        final String text = htmlText(matcher.group(1));
        final Matcher digits = Pattern.compile("\\d+").matcher(text);
        if (digits.find()) {
            try {
                return Integer.parseInt(digits.group());
            } catch (final NumberFormatException ignored) {
                return 0;
            }
        }
        return arabicNumber(text);
    }

    private static int arabicNumber(final String text) {
        final String[][] words = {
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
        for (int i = 0; i < words.length; i++) {
            for (final String word : words[i]) {
                if (text.contains(word)) {
                    return i + 1;
                }
            }
        }
        return 0;
    }

    private static String innerTitle(final String html) {
        final Matcher matcher = Pattern.compile("<h2[^>]*>(.*?)</h2>", Pattern.DOTALL)
                .matcher(html);
        return matcher.find() ? htmlText(matcher.group(1)) : "";
    }

    private static String watchUrl(final String pageUrl) {
        String url = pageUrl;
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (url.endsWith("/watch")) {
            return url;
        }
        return url + "/watch";
    }

    private static String checked(final String html, final String what) {
        if (html == null || html.trim().isEmpty()) {
            throw new IllegalStateException("لم تُرجع " + what + " أي محتوى.");
        }
        final String lower = html.toLowerCase(Locale.ROOT);
        if (lower.contains("just a moment") || lower.contains("cf-challenge")) {
            throw new IllegalStateException(
                    "CimaClub يحظر الطلب بفحص أمني حاليًا. حاول لاحقًا.");
        }
        return html;
    }

    private Map<String, String> headers(final String referer) {
        final Map<String, String> headers = new HashMap<>();
        headers.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        headers.put("Accept-Language", "ar,en-US;q=0.8,en;q=0.7");
        if (referer != null) {
            headers.put("Referer", referer);
        }
        return headers;
    }

    private static boolean isMixdrop(final String url) {
        final String host = Urls.hostOf(url);
        return host != null && (host.contains("mixdrop") || host.contains("mxdrop"));
    }

    private static String yearOf(final String value) {
        if (value == null) {
            return "";
        }
        final Matcher matcher = YEAR.matcher(value);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static String htmlText(final String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw;
        for (int i = 0; i < 2; i++) {
            value = value.replace("&amp;", "&").replace("&quot;", "\"")
                    .replace("&#039;", "'").replace("&#39;", "'")
                    .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ");
        }
        final Matcher numeric = Pattern.compile("&#(\\d+);").matcher(value);
        final StringBuffer out = new StringBuffer();
        while (numeric.find()) {
            try {
                numeric.appendReplacement(out, Matcher.quoteReplacement(
                        String.valueOf((char) Integer.parseInt(numeric.group(1)))));
            } catch (final NumberFormatException e) {
                numeric.appendReplacement(out, Matcher.quoteReplacement(numeric.group()));
            }
        }
        numeric.appendTail(out);
        return Text.clean(out.toString().replaceAll("<[^>]+>", " "));
    }

    private static String firstNonEmpty(final String... values) {
        for (final String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return "";
    }

    /** CimaClub prefixes watch pages and their metadata with "مشاهدة"; it adds no value. */
    private static String cleanName(final String raw) {
        String value = Text.clean(raw);
        while (value.startsWith("مشاهدة ")) {
            value = value.substring("مشاهدة ".length()).trim();
        }
        return value;
    }

    private static String cleanDescription(final String raw) {
        String value = cleanName(raw);
        value = value.replace("مشاهدة مشاهدة", "مشاهدة");
        final int suffix = value.indexOf(" | CIMACLUB");
        if (suffix > 0) {
            value = value.substring(0, suffix).trim();
        }
        return value;
    }

    private static final class Block {
        String url;
        String title = "";
        String category = "";
        String poster;
    }

    private static final class Season {
        final String url;
        final int number;

        Season(final String url, final int number) {
            this.url = url;
            this.number = number;
        }
    }
}
