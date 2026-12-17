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
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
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
 * Shared implementation of the WordPress based Arabic sites.
 *
 * <p>Search, movie/series splitting and the episode list come from the REST API, so every
 * site only has to describe where its player links live. The generic episode list uses the
 * full-text search with up to 200 posts, which covers every season most of these sites keep.</p>
 */
public abstract class WpProvider implements Provider {

    private static final Pattern SEASON_DIGITS = Pattern.compile(
            "الموسم\\s*(\\d{1,2})", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEASON_WORD = Pattern.compile(
            "الموسم\\s+(الاول|الأول|الثاني|الثالث|الرابع|الخامس|السادس|السابع|الثامن|التاسع"
                    + "|العاشر|الحادي\\s+عشر|الثاني\\s+عشر|الاخير|الأخير)", Pattern.CASE_INSENSITIVE);
    private static final Pattern EPISODE_DIGITS = Pattern.compile(
            "الحلقة\\s*(\\d{1,4})", Pattern.CASE_INSENSITIVE);
    private static final Pattern EPISODE_WORD = Pattern.compile(
            "الحلقة\\s+(الاول[يى]|الأول[يى]|الثاني[ةه]|الثالث[ةه]|الرابع[ةه]|الخامس[ةه]"
                    + "|السادس[ةه]|السابع[ةه]|الثامن[ةه]|التاسع[ةه]|العاشر[ةه]"
                    + "|الحادي[ةه]?\\s+عشر|الثاني[ةه]?\\s+عشر|الاخير[ةه]|الأخير[ةه])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_SEASON = Pattern.compile(
            "(?:^|[-_/])s(\\d{1,2})[-_ ]?e\\d{1,4}(?:[-_/]|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_SEASON_WORD = Pattern.compile(
            "(?:season|الموسم)[-_ ]?(\\d{1,2})", Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_EPISODE = Pattern.compile(
            "(?:^|[-_/])e(\\d{1,4})(?:[-_/]|$)|(?:episode|الحلقة)[-_ ]?(\\d{1,4})",
            Pattern.CASE_INSENSITIVE);

    private static final Map<String, Integer> ORDINALS = new LinkedHashMap<>();

    static {
        ORDINALS.put("الاول", 1);
        ORDINALS.put("الأول", 1);
        ORDINALS.put("الاولي", 1);
        ORDINALS.put("الأولى", 1);
        ORDINALS.put("الثاني", 2);
        ORDINALS.put("الثانية", 2);
        ORDINALS.put("الثالث", 3);
        ORDINALS.put("الثالثة", 3);
        ORDINALS.put("الرابع", 4);
        ORDINALS.put("الرابعة", 4);
        ORDINALS.put("الخامس", 5);
        ORDINALS.put("الخامسة", 5);
        ORDINALS.put("السادس", 6);
        ORDINALS.put("السادسة", 6);
        ORDINALS.put("السابع", 7);
        ORDINALS.put("السابعة", 7);
        ORDINALS.put("الثامن", 8);
        ORDINALS.put("الثامنة", 8);
        ORDINALS.put("التاسع", 9);
        ORDINALS.put("التاسعة", 9);
        ORDINALS.put("العاشر", 10);
        ORDINALS.put("العاشرة", 10);
        ORDINALS.put("الحادي عشر", 11);
        ORDINALS.put("الحادية عشر", 11);
        ORDINALS.put("الثاني عشر", 12);
        ORDINALS.put("الثانية عشر", 12);
        ORDINALS.put("الاخير", 13);
        ORDINALS.put("الأخير", 13);
        ORDINALS.put("الاخيرة", 13);
        ORDINALS.put("الأخيرة", 13);
    }

    protected final String baseUrl;

    protected WpProvider(final String baseUrl, final String defaultBase) {
        String base = Text.empty(baseUrl) ? defaultBase : baseUrl.trim();
        if (Urls.https(base) == null) {
            base = defaultBase;
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        this.baseUrl = base;
    }

    protected String base() {
        return baseUrl;
    }

    @Override
    public String displayName() {
        return id();
    }

    @Override
    public List<MediaItem> search(final Downloader downloader, final String rawQuery)
            throws Exception {
        final String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) {
            return Collections.emptyList();
        }
        final String lower = query.toLowerCase(Locale.ROOT);
        final boolean wantDubbed = !lower.contains("مدبلج") && !lower.contains("dubbed");
        // Run the plain and dubbed searches at the same time; serially they doubled the
        // latency of every WordPress provider.
        final Future<List<Wp.Post>> baseFuture = Parallel.submit(
                () -> Wp.searchAll(downloader, baseUrl, query, 100, 2));
        final Future<List<Wp.Post>> dubbedFuture = wantDubbed ? Parallel.submit(() -> {
            final List<Wp.Post> extra = new ArrayList<>();
            for (final Wp.Post post : Wp.searchAll(downloader, baseUrl,
                    query + " مدبلج", 30, 1)) {
                if (Wp.dubbed(post.title) && Wp.matches(query, post.title)) {
                    extra.add(post);
                }
            }
            return extra;
        }) : null;
        final List<Wp.Post> posts = new ArrayList<>(
                Parallel.getQuietly(baseFuture, 25000, Collections.emptyList()));
        if (dubbedFuture != null) {
            posts.addAll(Parallel.getQuietly(dubbedFuture, 25000, Collections.emptyList()));
        }

        final List<MediaItem> items = new ArrayList<>();
        final Map<String, Wp.Post> movies = new LinkedHashMap<>();
        final Map<String, Wp.Post> series = new LinkedHashMap<>();
        for (final Wp.Post post : posts) {
            if (post.title.isEmpty()) {
                continue;
            }
            if (post.title.contains("فيلم")) {
                if (Wp.matches(query, post.title)) {
                    movies.putIfAbsent(movieKey(post.title), post);
                }
            } else if (Wp.isSeries(post.title)) {
                final String show = Wp.showTitle(post.title);
                if (!show.isEmpty() && Wp.matches(query, post.title)) {
                    // Keep every dubbing edition separate (مدبلج / مدبلج مصري / خليجي ...).
                    final String key = Wp.showKey(show) + Wp.flavorKey(post.title);
                    series.putIfAbsent(key, post);
                }
            } else if (Wp.matches(query, post.title)) {
                movies.putIfAbsent(movieKey(post.title), post);
            }
        }

        for (final Wp.Post post : movies.values()) {
            final MediaItem item = movieItem(post);
            if (item != null) {
                items.add(item);
            }
        }
        for (final Wp.Post post : series.values()) {
            items.add(seriesItem(post));
        }
        return items;
    }

    private static String movieKey(final String title) {
        // Strip the dubbing marker from the base key, then append the full flavor
        // (including the dubbing language) so different dubs never collapse together.
        final String base = Wp.stripFlavor(Wp.movieTitle(title));
        return Wp.showKey(base) + Wp.flavorKey(title);
    }

    protected MediaItem movieItem(final Wp.Post post) {
        final String title = Wp.movieTitle(post.title);
        if (title.isEmpty()) {
            return null;
        }
        return new MediaItem(id(), post.link, title, post.poster, Wp.year(post.title),
                MediaItem.MOVIE, null);
    }

    protected MediaItem seriesItem(final Wp.Post post) {
        String title = Wp.showTitle(post.title);
        if (title.isEmpty()) {
            title = Wp.movieTitle(post.title);
        }
        if (Wp.dubbed(post.title) && !title.contains("مدبلج")) {
            title = title + " مدبلج";
        }
        return new MediaItem(id(), post.link, title, post.poster, null,
                MediaItem.SERIES, null);
    }

    @Override
    public SeriesDetails series(final Downloader downloader, final String seriesId,
                                final String titleHint) throws Exception {
        final SeriesDetails details = new SeriesDetails();
        details.title = Text.empty(titleHint) ? "مسلسل" : titleHint.trim();
        details.uploader = displayName();

        String hint = Wp.stripFlavor(details.title);
        if (hint.isEmpty()) {
            hint = details.title;
        }
        final boolean dubbed = Wp.dubbed(details.title);
        final String hintFlavor = Wp.flavorKey(details.title);

        final Set<String> seen = new LinkedHashSet<>();
        final List<Wp.Post> posts = new ArrayList<>();
        final Set<String> seenLinks = new LinkedHashSet<>();
        final boolean searchDubbed = dubbed || !Wp.dubbed(hint);
        final String searchHint = hint;
        // Fetch the episode index and the series page concurrently with both searches.
        final Future<List<Wp.Post>> baseFuture = Parallel.submit(
                () -> Wp.searchAll(downloader, baseUrl, searchHint, 100, 2));
        final Future<List<Wp.Post>> dubbedFuture = searchDubbed ? Parallel.submit(
                () -> Wp.searchAll(downloader, baseUrl, searchHint + " مدبلج", 100, 2)) : null;
        final Future<String> pageFuture = seriesId != null && !seriesId.isEmpty()
                ? Parallel.submit(() -> Http.body(downloader, seriesId,
                Wp.headers(baseUrl + "/"))) : null;
        for (final Wp.Post post : Parallel.getQuietly(baseFuture, 25000,
                Collections.emptyList())) {
            if (seenLinks.add(post.link)) {
                posts.add(post);
            }
        }
        if (dubbedFuture != null) {
            // Some sites store the dub marker on the episode pages only, so search with the
            // suffix too when the selected item is a dubbed release.
            for (final Wp.Post post : Parallel.getQuietly(dubbedFuture, 25000,
                    Collections.emptyList())) {
                if (seenLinks.add(post.link)) {
                    posts.add(post);
                }
            }
        }
        if (pageFuture != null) {
            final String page = Parallel.getQuietly(pageFuture, 8000, null);
            if (page != null) {
                try {
                    details.poster = Wp.ogImage(page);
                    details.description = Wp.description(page);
                    final String heading = Wp.h1(page);
                    if (!heading.isEmpty() && details.title.length() < 4) {
                        details.title = Wp.showTitle(heading);
                    }
                } catch (final Exception ignored) {
                    // the episode list below is more important than extra metadata
                }
            }
        }

        final List<Wp.Post> sameShow = new ArrayList<>();
        for (final Wp.Post post : posts) {
            if (!Wp.isEpisode(post.title)) {
                continue;
            }
            if (!Wp.sameShow(Wp.showTitle(post.title), hint)) {
                continue;
            }
            final String show = Wp.showTitle(post.title);
            if (show.isEmpty()) {
                continue;
            }
            sameShow.add(post);
        }
        // Prefer the exact dubbing edition, then the same dub/sub class, and only fall back
        // to every matching episode when the site did not repeat the marker on each post.
        List<Wp.Post> selected = new ArrayList<>();
        for (final Wp.Post post : sameShow) {
            if (Wp.flavorKey(post.title).equals(hintFlavor)) {
                selected.add(post);
            }
        }
        if (selected.isEmpty()) {
            for (final Wp.Post post : sameShow) {
                if (Wp.dubbed(post.title) == dubbed) {
                    selected.add(post);
                }
            }
        }
        if (selected.isEmpty()) {
            selected = sameShow;
        }

        int fallback = 1;
        for (final Wp.Post post : selected) {
            if (!seen.add(post.link)) {
                continue;
            }
            addEpisode(details, post.link, post.title, post.poster, fallback);
            fallback++;
        }

        if (details.episodes.isEmpty()) {
            fallbackEpisodes(downloader, seriesId, hint, dubbed, details, seen);
        }
        if (details.episodes.isEmpty() && seriesId != null && !seriesId.isEmpty()
                && Wp.isEpisode(seriesId)) {
            // A search hit is itself a playable episode even when the API returns nothing.
            addEpisode(details, seriesId, titleHint, details.poster, 1);
        }
        if (details.episodes.isEmpty()) {
            throw new IllegalStateException("لم يتم العثور على حلقات لهذا المسلسل على "
                    + displayName() + ".");
        }

        Collections.sort(details.episodes, (a, b) -> {
            if (a.season != b.season) {
                return Integer.compare(a.season, b.season);
            }
            return Integer.compare(a.episode, b.episode);
        });
        if (details.poster == null || details.poster.isEmpty()) {
            for (final EpisodeRef episode : details.episodes) {
                if (episode.poster != null && !episode.poster.isEmpty()) {
                    details.poster = episode.poster;
                    break;
                }
            }
        }
        return details;
    }

    /** Site specific rescue when the REST search cannot list the episodes. */
    protected void fallbackEpisodes(final Downloader downloader, final String seriesId,
                                    final String hint, final boolean dubbed,
                                    final SeriesDetails details, final Set<String> seen)
            throws Exception {
        // no-op by default
    }

    protected void addEpisode(final SeriesDetails details, final String url,
                              final String rawTitle, final String poster,
                              final int fallbackNumber) {
        final String link = Urls.https(url);
        if (link == null) {
            return;
        }
        final String decoded = Urls.decode(link);
        int season = seasonNumber(rawTitle);
        if (season <= 0) {
            season = seasonNumber(decoded);
        }
        if (season <= 0) {
            season = 1;
        }
        int episode = episodeNumber(rawTitle);
        if (episode <= 0) {
            episode = episodeNumber(decoded);
        }
        if (episode <= 0) {
            episode = fallbackNumber;
        }
        final String title = rawTitle == null || rawTitle.trim().isEmpty()
                ? "الحلقة " + episode : rawTitle.trim();
        details.episodes.add(new EpisodeRef(link, link, title, poster, season, episode, 0));
    }

    protected static int seasonNumber(final String value) {
        if (value == null) {
            return 0;
        }
        Matcher matcher = SEASON_DIGITS.matcher(value);
        if (matcher.find()) {
            return number(matcher.group(1));
        }
        matcher = SEASON_WORD.matcher(value);
        if (matcher.find()) {
            return ordinal(matcher.group(1));
        }
        matcher = URL_SEASON.matcher(value);
        if (matcher.find()) {
            return number(matcher.group(1));
        }
        matcher = URL_SEASON_WORD.matcher(value);
        if (matcher.find()) {
            return number(matcher.group(1));
        }
        return 0;
    }

    protected static int episodeNumber(final String value) {
        if (value == null) {
            return 0;
        }
        Matcher matcher = EPISODE_DIGITS.matcher(value);
        if (matcher.find()) {
            return number(matcher.group(1));
        }
        matcher = URL_EPISODE.matcher(value);
        if (matcher.find()) {
            return number(matcher.group(1) != null ? matcher.group(1) : matcher.group(2));
        }
        matcher = EPISODE_WORD.matcher(value);
        if (matcher.find()) {
            return ordinal(matcher.group(1));
        }
        return 0;
    }

    private static int number(final String value) {
        try {
            return Integer.parseInt(value);
        } catch (final Exception e) {
            return 0;
        }
    }

    private static int ordinal(final String value) {
        final String cleaned = Text.clean(value);
        final Integer direct = ORDINALS.get(cleaned);
        if (direct != null) {
            return direct;
        }
        for (final Map.Entry<String, Integer> entry : ORDINALS.entrySet()) {
            if (cleaned.contains(entry.getKey())) {
                return entry.getValue();
            }
        }
        return 0;
    }

    // ------------------------------------------------------------------
    // Playback
    // ------------------------------------------------------------------

    /** Collects every supported host and turns it into a PipePipe stream. */
    protected void addEmbeds(final Downloader downloader, final List<String> embeds,
                             final String pageUrl, final MediaDetails details) {
        final List<String> unique = new ArrayList<>(new LinkedHashSet<>(embeds));
        if (!unique.isEmpty()) {
            final String referer = Http.origin(pageUrl) + "/";
            final List<ResolvedStream> hlsStreams = new ArrayList<>();
            for (final ResolvedStream stream : Resolvers.resolve(downloader, unique, 8,
                    referer)) {
                if (stream == null || stream.url == null) {
                    continue;
                }
                if (isHls(stream.url)) {
                    hlsStreams.add(stream);
                } else {
                    final String quality = Text.empty(stream.quality)
                            ? "Auto" : stream.quality;
                    final String label = Text.empty(stream.server)
                            ? quality : quality + " · " + stream.server;
                    final VideoStream video = MediaDetails.video(
                            "wp" + details.videoStreams.size(), stream.url, label,
                            stream.headers, stream.server);
                    if (video != null) {
                        details.videoStreams.add(video);
                    }
                }
            }
            if (hlsStreams.size() == 1) {
                final ResolvedStream stream = hlsStreams.get(0);
                addHls(downloader, stream.url, stream.headers, stream.server, details);
            } else if (hlsStreams.size() > 1) {
                exposeHlsInParallel(downloader, hlsStreams, details);
            }
        }
        if (details.videoStreams.isEmpty() && Text.empty(details.hlsUrl)) {
            throw new IllegalStateException("لم تُرجع سيرفرات " + displayName()
                    + " ملفًا قابلًا للتشغيل حاليًا.");
        }
        details.hlsUrl = details.hlsUrl == null ? "" : details.hlsUrl;
    }

    private static boolean isHls(final String url) {
        return HlsExposure.looksLikeHls(url);
    }

    /** Fetches every HLS master at the same time, then merges the results in order. */
    private static void exposeHlsInParallel(final Downloader downloader,
                                            final List<ResolvedStream> streams,
                                            final MediaDetails details) {
        final List<Future<MediaDetails>> futures = new ArrayList<>();
        for (final ResolvedStream stream : streams) {
            futures.add(Parallel.submit(() -> {
                final MediaDetails part = new MediaDetails();
                if (!HlsExposure.expose(downloader, stream.url, stream.headers,
                        stream.server, part)) {
                    part.videoStreams.clear();
                }
                return part;
            }));
        }
        for (int i = 0; i < streams.size(); i++) {
            final ResolvedStream stream = streams.get(i);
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

    /** Splits an HLS master into selectable qualities, audio tracks and subtitles. */
    protected void addHls(final Downloader downloader, final String masterUrl,
                          final Map<String, String> headers, final String server,
                          final MediaDetails details) {
        // Exposes every variant and EXT-X-MEDIA audio/subtitle rendition. A master with
        // separate audio is turned into video-only variants plus real AudioStream entries,
        // which is what makes PipePipe's audio-language menu list every dubbing.
        if (HlsExposure.expose(downloader, masterUrl, headers, server, details)) {
            return;
        }
        if (Text.empty(details.hlsUrl)) {
            details.hlsUrl = masterUrl;
            details.manifestHeaders = headers;
        }
    }

    protected static String firstIframe(final String html) {
        return Html.first(html, "<iframe[^>]*src=\"([^\"]+)\"");
    }

    protected static List<String> iframes(final String html) {
        final List<String> out = new ArrayList<>();
        final Matcher matcher = Pattern.compile("<iframe[^>]*src=\"([^\"]+)\"",
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(html == null ? "" : html);
        while (matcher.find()) {
            final String url = Urls.https(Html.decode(matcher.group(1)));
            if (url != null) {
                out.add(url);
            }
        }
        return out;
    }

    protected static List<String> attrs(final String html, final String tagPattern,
                                        final String attribute) {
        final List<String> out = new ArrayList<>();
        final Matcher matcher = Pattern.compile(tagPattern,
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(html == null ? "" : html);
        while (matcher.find()) {
            final String value = Html.attr(matcher.group(0), attribute);
            final String url = Urls.https(Html.decode(value));
            if (url != null) {
                out.add(url);
            }
        }
        return out;
    }
}
