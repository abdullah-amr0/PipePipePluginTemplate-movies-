package com.abdullah.movies.provider;

import com.abdullah.movies.model.EpisodeRef;
import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.model.MediaItem;
import com.abdullah.movies.model.SeriesDetails;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * NetMirror: an API backed mirror of Netflix, Prime Video and Hotstar/Disney+.
 *
 * <p>Every catalogue is a separate provider id so search results can name the source.
 * The API hands out a single HLS master playlist with all qualities and audio languages,
 * plus the Referer the player has to send.</p>
 */
public final class NetMirrorProvider implements Provider {

    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:136.0) "
                    + "Gecko/20100101 Firefox/136.0 /OS.GatuNewTV v1.0";
    private static final String DEFAULT_REFERER = "https://net89.cc";

    private static final String[] DOMAIN_CANDIDATES = {
            "https://tv.imgcdn.kim",
            "aHR0cHM6Ly9tb2JpbGVkZXRlY3RzLmNvbQ==",
            "aHR0cHM6Ly9tb2JpbGVkZXRlY3QuYXBw",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0LmFydA==",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0LmNj",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0LmNsaWNr",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0Lmluaw==",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0LmxpdmU=",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0LnBybw==",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0LnNob3A=",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0LnNpdGU=",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0LnNwYWNl",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0LnN0b3Jl",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0LnZpcA==",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0Lndpa2k=",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0Lnh5eg==",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5hcnQ=",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5jYw==",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5pbmZv",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5pbms=",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5saXZl",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5wcm8=",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0cy5zdG9yZQ==",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0cy50b3A=",
            "aHR0cHM6Ly9tb2JpZGV0ZWN0cy54eXo="
    };

    private static volatile String apiBase;
    private static final Object BASE_LOCK = new Object();

    /**
     * NetMirror rate-limits (and then serves an abuse slate to) clients that fire many API
     * calls at once. Search used to request a post.php for every result of every catalogue
     * in parallel (dozens of calls in a burst). All catalogue requests now share one global
     * pacer so different providers cannot accidentally multiply the burst again.
     */
    private static final Object PACER_LOCK = new Object();
    private static final long REQUEST_GAP_MS = 380L;
    private static long nextRequestAtMs;

    private static final int CACHE_SIZE = 300;
    private static final Map<String, JsonObject> POST_CACHE = lru(CACHE_SIZE);
    private static final Map<String, JsonObject> EPISODES_CACHE = lru(200);

    private final String id;
    private final String name;
    private final String catalog;

    public NetMirrorProvider(final String id, final String name, final String catalog) {
        this.id = id;
        this.name = name;
        this.catalog = catalog;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String displayName() {
        return name;
    }

    @Override
    public List<MediaItem> search(final Downloader downloader, final String query)
            throws Exception {
        final String base = base(downloader);
        pace();
        final String body = Http.body(downloader,
                base + "/newtv/search.php?s=" + Urls.encode(query), headersWithCatalog(false));
        final JsonObject root = JsonParser.object().from(body);
        final JsonArray results = root.getArray("searchResult");
        if (results == null || results.isEmpty()) {
            return Collections.emptyList();
        }

        // Resolving each result needs one post.php call. Ten results per catalogue keeps
        // searches useful while staying well inside NetMirror's rate budget.
        final int count = Math.min(results.size(), 10);
        final List<Callable<MediaItem>> tasks = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            final Object raw = results.get(i);
            if (!(raw instanceof JsonObject)) {
                continue;
            }
            final String searchId = ((JsonObject) raw).getString("id", "");
            final String searchTitle = Text.clean(((JsonObject) raw).getString("t", ""));
            if (searchId.isEmpty() || searchTitle.isEmpty()) {
                continue;
            }
            tasks.add(() -> {
                try {
                    return toItem(downloader, base, searchId, searchTitle);
                } catch (final Exception e) {
                    return new MediaItem(id, searchId, searchTitle, null, "", MediaItem.MOVIE,
                            null);
                }
            });
        }

        final List<MediaItem> items = new ArrayList<>();
        final ExecutorService pool = Executors.newFixedThreadPool(2, runnable -> {
            final Thread thread = new Thread(runnable, "netmirror-search");
            thread.setDaemon(true);
            return thread;
        });
        try {
            final List<Future<MediaItem>> futures = pool.invokeAll(tasks, 26, TimeUnit.SECONDS);
            for (final Future<MediaItem> future : futures) {
                try {
                    if (!future.isCancelled()) {
                        final MediaItem item = future.get();
                        if (item != null) {
                            items.add(item);
                        }
                    }
                } catch (final Exception ignored) {
                    // one broken title must not hide the rest of the results
                }
            }
        } finally {
            pool.shutdownNow();
        }
        return items;
    }

    private MediaItem toItem(final Downloader downloader, final String base,
                             final String searchId, final String searchTitle) throws Exception {
        final JsonObject post = post(downloader, base, searchId);
        final String title = firstNonEmpty(post.getString("title", ""),
                post.getString("title_name", ""), searchTitle);
        final String mainId = firstNonEmpty(post.getString("main_id", ""), searchId);
        final boolean series = isSeries(post);
        final String poster = poster(post.getString("main_poster", ""), searchId);
        final String year = post.getString("year", "");
        return new MediaItem(id, mainId, title, poster, year,
                series ? MediaItem.SERIES : MediaItem.MOVIE, null);
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) throws Exception {
        final String base = base(downloader);
        pace();
        final JsonObject player = JsonParser.object().from(Http.body(downloader,
                base + "/newtv/player.php?id=" + Urls.encode(mediaId), headersWithCatalog(false)));
        final String video = Urls.https(player.getString("video_link", ""));
        if (video == null) {
            throw new IllegalStateException(errorOf(player, "No playable link was returned."));
        }

        final MediaDetails details = new MediaDetails();
        details.uploader = name;
        details.hlsUrl = video;
        details.description = "";
        details.manifestHeaders = new LinkedHashMap<>();
        final String referer = firstNonEmpty(player.getString("referer", ""), DEFAULT_REFERER);
        details.manifestHeaders.put("Referer", referer);
        details.manifestHeaders.put("User-Agent", USER_AGENT);
        exposeHlsRenditions(downloader, video, details);

        if (seriesId != null && !seriesId.isEmpty()) {
            final JsonObject show;
            try {
                show = post(downloader, base, seriesId);
            } catch (final Exception e) {
                details.title = firstNonEmpty(player.getString("title", ""), titleHint);
                return details;
            }
            details.title = firstNonEmpty(player.getString("title", ""),
                    show.getString("title", ""), titleHint);
            details.description = Text.clean(show.getString("desc", ""));
            if (details.description.isEmpty()) {
                details.description = Text.clean(player.getString("ep_title", ""));
            }
            final String episode = player.getString("ep", "");
            if (!episode.isEmpty()) {
                details.title = details.title + " " + episode;
            }
            final String epTitle = Text.clean(player.getString("ep_title", ""));
            if (!epTitle.isEmpty()) {
                details.title = details.title + " - " + epTitle;
            }
            details.poster = poster(show.getString("ep_poster", ""), mediaId);
            if (details.poster == null) {
                details.poster = poster(show.getString("main_poster", ""), seriesId);
            }
            details.durationSeconds = episodeDuration(show, mediaId);
        } else {
            details.title = firstNonEmpty(player.getString("title", ""), titleHint);
            final JsonObject show;
            try {
                show = post(downloader, base, mediaId);
            } catch (final Exception e) {
                return details;
            }
            details.title = firstNonEmpty(show.getString("title", ""),
                    show.getString("title_name", ""), details.title);
            details.description = Text.clean(show.getString("desc", ""));
            details.poster = poster(show.getString("main_poster", ""), mediaId);
            details.durationSeconds = Text.runtimeSeconds(show.getString("runtime", ""));
        }
        return details;
    }

    /**
     * NetMirror's player endpoint returns an HLS master whose video variants are video-only
     * and whose audio languages are separate {@code EXT-X-MEDIA} renditions. Splitting them
     * gives PipePipe a real quality menu (480p/720p/1080p) and its native audio-track menu
     * with every dub available for the title, instead of silently playing the first one.
     */
    private void exposeHlsRenditions(final Downloader downloader, final String masterUrl,
                                     final MediaDetails details) {
        final Map<String, String> headers = details.manifestHeaders;
        try {
            final HlsPlaylist playlist = HlsPlaylist.parse(masterUrl,
                    Http.body(downloader, masterUrl, headers));
            if (playlist == null || playlist.variants.isEmpty()) {
                return;
            }
            final boolean separateAudio = playlist.hasSeparateAudio();

            for (int i = 0; i < playlist.variants.size(); i++) {
                final HlsPlaylist.Variant variant = playlist.variants.get(i);
                final VideoStream.Builder builder = new VideoStream.Builder()
                        .setId("hls_" + i + "_" + variant.resolution)
                        .setContent(variant.uri, true)
                        .setIsVideoOnly(separateAudio)
                        .setResolution(variant.resolution)
                        .setMediaFormat(MediaFormat.MPEG_4)
                        .setDeliveryMethod(DeliveryMethod.HLS);
                builder.setRequestHeaders(headers);
                try {
                    details.videoStreams.add(builder.build());
                } catch (final Exception ignored) {
                    // one malformed variant must not hide the others
                }
            }

            if (separateAudio) {
                // Adaptive "Auto" entry. Audio is deliberately removed from this manifest so
                // the player merges exactly the language selected in its audio menu.
                try {
                    final VideoStream auto = new VideoStream.Builder()
                            .setId("hls_auto")
                            .setContent(playlist.videoOnlyMaster(), false)
                            .setManifestUrl(masterUrl)
                            .setIsVideoOnly(true)
                            .setResolution("Auto")
                            .setMediaFormat(MediaFormat.MPEG_4)
                            .setDeliveryMethod(DeliveryMethod.HLS)
                            .build();
                    auto.setRequestHeaders(headers);
                    details.videoStreams.add(auto);
                } catch (final Exception ignored) {
                    // explicit variants still play
                }

                addAudioRenditions(playlist, headers, details);
                details.hlsUrl = "";
            } else {
                // The variants already contain audio. Do not add the full master as well,
                // otherwise the player would expose the same source twice.
                details.hlsUrl = "";
            }

            addSubtitleRenditions(playlist, headers, details);
        } catch (final Exception ignored) {
            // Keep the plain master URL as a fallback when the playlist cannot be fetched.
        }
    }

    private static void addAudioRenditions(final HlsPlaylist playlist,
                                           final Map<String, String> headers,
                                           final MediaDetails details) {
        if (playlist.audio.isEmpty()) {
            return;
        }
        int arabic = -1;
        int manifestDefault = -1;
        int english = -1;
        for (int i = 0; i < playlist.audio.size(); i++) {
            final HlsPlaylist.Rendition rendition = playlist.audio.get(i);
            final String locale = localeOf(rendition.language, rendition.name);
            final String name = rendition.name == null ? "" : rendition.name.toLowerCase(Locale.ROOT);
            if (isArabic(locale, name)) {
                if (arabic < 0) {
                    arabic = i;
                }
            }
            if ("en".equals(locale) && english < 0) {
                english = i;
            }
            if (rendition.isDefault && manifestDefault < 0) {
                manifestDefault = i;
            }
        }
        final int preferred = arabic >= 0 ? arabic
                : manifestDefault >= 0 ? manifestDefault
                : english >= 0 ? english : 0;

        final Map<String, Integer> seen = new LinkedHashMap<>();
        for (int i = 0; i < playlist.audio.size(); i++) {
            final HlsPlaylist.Rendition rendition = playlist.audio.get(i);
            final String locale = localeOf(rendition.language, rendition.name);
            String trackId = locale;
            final Integer count = seen.get(locale);
            if (count == null) {
                seen.put(locale, 1);
            } else {
                seen.put(locale, count + 1);
                trackId = locale + "." + (count + 1);
            }
            String name = rendition.name == null || rendition.name.trim().isEmpty()
                    ? displayName(locale) : rendition.name.trim();
            if (i == preferred) {
                name = name + (arabic >= 0 ? " (Default)" : " (Original)");
            }
            try {
                final AudioStream.Builder builder = new AudioStream.Builder()
                        .setId("audio_" + i + "_" + locale)
                        .setContent(rendition.uri, true)
                        .setMediaFormat(MediaFormat.M4A)
                        .setCodec("aac")
                        .setAverageBitrate(128000)
                        .setDeliveryMethod(DeliveryMethod.HLS)
                        .setAudioTrackId(trackId)
                        .setAudioTrackName(name)
                        .setAudioLocale(locale);
                builder.setRequestHeaders(headers);
                details.audioStreams.add(builder.build());
            } catch (final Exception ignored) {
                // keep the other languages available
            }
        }
    }

    private static void addSubtitleRenditions(final HlsPlaylist playlist,
                                              final Map<String, String> headers,
                                              final MediaDetails details) {
        // Duplicate language tags are common (normal track + closed captions). Keep one per
        // tag, preferring the plain track over the "[CC]" / "(1)" variants.
        final Map<String, HlsPlaylist.Rendition> unique = new LinkedHashMap<>();
        for (final HlsPlaylist.Rendition rendition : playlist.subtitles) {
            final String tag = localeOf(rendition.language, rendition.name);
            if (tag.isEmpty() || "und".equalsIgnoreCase(tag)) {
                continue;
            }
            final HlsPlaylist.Rendition present = unique.get(tag);
            if (present == null || simplerName(rendition.name, present.name)) {
                unique.put(tag, rendition);
            }
        }
        int index = 0;
        final Set<String> seenUrls = new HashSet<>();
        for (final Map.Entry<String, HlsPlaylist.Rendition> entry : unique.entrySet()) {
            final String tag = entry.getKey();
            final String url = subtitleFileUrl(entry.getValue().uri);
            if (url == null || !seenUrls.add(url)) {
                continue;
            }
            try {
                final SubtitlesStream.Builder builder = new SubtitlesStream.Builder()
                        .setId("sub_" + tag + "_" + index++)
                        .setContent(url, true)
                        .setMediaFormat(MediaFormat.VTT)
                        .setLanguageCode(tag)
                        .setAutoGenerated(false);
                builder.setRequestHeaders(headers);
                details.subtitles.add(builder.build());
            } catch (final Exception ignored) {
                // an unusual language tag must not break playback
            }
        }
    }

    private static boolean simplerName(final String candidate, final String present) {
        return simpleName(candidate) && !simpleName(present);
    }

    private static boolean simpleName(final String name) {
        return name != null && !name.contains("[") && !name.contains("(");
    }

    private static String subtitleFileUrl(final String playlistUrl) {
        if (playlistUrl == null) {
            return null;
        }
        // The subtitle rendition is a one-file HLS playlist whose only segment is the VTT.
        // NetMirror exposes both, and the VTT file is the same URL with a different suffix.
        final String vtt = playlistUrl.replaceAll("(?i)\\.m3u8(?=$|[?#])", ".vtt");
        // Some tracks are named like "en.[CC].vtt"; brackets are legal in the CDN path but
        // some HTTP clients refuse them unless they are percent-encoded.
        return vtt.replace(" ", "%20")
                .replace("[", "%5B")
                .replace("]", "%5D")
                .replace("(", "%28")
                .replace(")", "%29");
    }

    private static boolean isArabic(final String locale, final String name) {
        return "ar".equals(locale) || "ara".equals(locale)
                || name.contains("arab") || name.contains("عرب");
    }

    private static String displayName(final String locale) {
        try {
            final Locale parsed = Locale.forLanguageTag(locale);
            final String name = parsed.getDisplayLanguage(Locale.ENGLISH);
            if (!name.isEmpty()) {
                return name;
            }
        } catch (final Exception ignored) {
            // fall through
        }
        return locale;
    }

    /** Maps the ISO 639-2 codes Netflix uses to the BCP-47 tags PipePipe expects. */
    private static String localeOf(final String language, final String name) {
        String tag = HlsPlaylist.languageTag(language);
        if (tag.isEmpty() || "und".equalsIgnoreCase(tag)) {
            final String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
            if (lower.contains("arab") || lower.contains("عرب")) {
                return "ar";
            }
            return "und";
        }
        switch (tag) {
            case "ara":
                return "ar";
            case "ben":
                return "bn";
            case "bul":
                return "bg";
            case "cat":
                return "ca";
            case "ces":
            case "cze":
                return "cs";
            case "dan":
                return "da";
            case "deu":
            case "ger":
                return "de";
            case "ell":
            case "gre":
                return "el";
            case "eng":
                return "en";
            case "eus":
            case "baq":
                return "eu";
            case "fil":
                return "fil";
            case "fin":
                return "fi";
            case "fra":
            case "fre":
                return "fr";
            case "glg":
                return "gl";
            case "heb":
                return "he";
            case "hin":
                return "hi";
            case "hrv":
                return "hr";
            case "hun":
                return "hu";
            case "ind":
                return "id";
            case "ita":
                return "it";
            case "jpn":
                return "ja";
            case "kan":
                return "kn";
            case "kor":
                return "ko";
            case "mal":
                return "ml";
            case "mar":
                return "mr";
            case "msa":
            case "may":
                return "ms";
            case "nld":
            case "dut":
                return "nl";
            case "nor":
            case "nob":
                return "nb";
            case "pol":
                return "pl";
            case "por":
                return "pt";
            case "ron":
            case "rum":
                return "ro";
            case "rus":
                return "ru";
            case "slk":
            case "slo":
                return "sk";
            case "slv":
                return "sl";
            case "spa":
                return "es";
            case "srp":
                return "sr";
            case "swe":
                return "sv";
            case "tam":
                return "ta";
            case "tel":
                return "te";
            case "tha":
                return "th";
            case "tur":
                return "tr";
            case "ukr":
                return "uk";
            case "vie":
                return "vi";
            case "zho":
            case "chi":
                return "zh";
            default:
                return tag;
        }
    }

    @Override
    public SeriesDetails series(final Downloader downloader, final String seriesId,
                                final String titleHint) throws Exception {
        final String base = base(downloader);
        final JsonObject show = post(downloader, base, seriesId);
        final SeriesDetails details = new SeriesDetails();
        details.title = firstNonEmpty(show.getString("title", ""),
                show.getString("title_name", ""), titleHint);
        details.description = Text.clean(show.getString("desc", ""));
        details.poster = poster(show.getString("main_poster", ""), seriesId);
        details.uploader = name;

        final JsonArray seasons = show.getArray("season");
        if (seasons != null && !seasons.isEmpty()) {
            for (int i = 0; i < seasons.size(); i++) {
                final Object raw = seasons.get(i);
                if (!(raw instanceof JsonObject)) {
                    continue;
                }
                final JsonObject season = (JsonObject) raw;
                final String seasonId = season.getString("id", "");
                if (seasonId.isEmpty()) {
                    continue;
                }
                addEpisodes(downloader, base, details, show, seasonId, i + 1);
            }
        } else {
            addEpisodeArray(details, show, show.getArray("episodes"), seriesId, 1);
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
        return details;
    }

    private void addEpisodes(final Downloader downloader, final String base,
                             final SeriesDetails details, final JsonObject show,
                             final String seasonId, final int seasonNumber) {
        JsonArray episodes = cachedEpisodes(downloader, base, seasonId);
        if (episodes == null) {
            return;
        }
        addEpisodeArray(details, show, episodes, seasonId, seasonNumber);
    }

    private JsonArray cachedEpisodes(final Downloader downloader, final String base,
                                     final String seasonId) {
        synchronized (EPISODES_CACHE) {
            final JsonObject cached = EPISODES_CACHE.get(catalog + ":" + seasonId);
            if (cached != null) {
                return cached.getArray("episodes");
            }
        }
        try {
            final JsonArray all = new JsonArray();
            int page = 1;
            while (page <= 20) {
                pace();
                final JsonObject response = JsonParser.object().from(Http.body(downloader,
                        base + "/newtv/episodes.php?id=" + Urls.encode(seasonId)
                                + "&page=" + page, headersWithCatalog(false)));
                final JsonArray episodes = response.getArray("episodes");
                if (episodes != null) {
                    all.addAll(episodes);
                }
                if (response.getInt("nextPageShow", 0) != 1 || episodes == null
                        || episodes.isEmpty()) {
                    break;
                }
                page++;
            }
            final JsonObject merged = new JsonObject();
            merged.put("episodes", all);
            synchronized (EPISODES_CACHE) {
                EPISODES_CACHE.put(catalog + ":" + seasonId, merged);
            }
            return all;
        } catch (final Exception e) {
            return null;
        }
    }

    private void addEpisodeArray(final SeriesDetails details, final JsonObject show,
                                 final JsonArray episodes, final String seriesId,
                                 final int seasonNumber) {
        if (episodes == null) {
            return;
        }
        final String template = show.getString("ep_poster", "");
        for (int i = 0; i < episodes.size(); i++) {
            final Object raw = episodes.get(i);
            if (!(raw instanceof JsonObject)) {
                continue;
            }
            final JsonObject episode = (JsonObject) raw;
            final String episodeId = episode.getString("id", "");
            if (episodeId.isEmpty()) {
                continue;
            }
            final int number = integer(firstNonEmpty(episode.getString("ep", ""),
                    infoValue(episode, "E")), i + 1);
            final long duration = infoDuration(episode);
            details.episodes.add(new EpisodeRef(episodeId, seriesId,
                    firstNonEmpty(Text.clean(episode.getString("t", "")),
                            "Episode " + number),
                    poster(template, episodeId), seasonNumber, number, duration));
        }
    }

    private JsonObject post(final Downloader downloader, final String base, final String id)
            throws Exception {
        final String key = catalog + ":" + id;
        synchronized (POST_CACHE) {
            final JsonObject cached = POST_CACHE.get(key);
            if (cached != null) {
                return cached;
            }
        }
        final Map<String, String> headers = headersWithCatalog(true);
        pace();
        final JsonObject response = JsonParser.object().from(
                Http.body(downloader, base + "/newtv/post.php?id=" + Urls.encode(id), headers));
        synchronized (POST_CACHE) {
            POST_CACHE.put(key, response);
        }
        return response;
    }

    /** Reserves the next global request slot and sleeps until it is due. */
    private static void pace() throws InterruptedException {
        final long waitMs;
        synchronized (PACER_LOCK) {
            final long now = System.currentTimeMillis();
            final long slot = Math.max(now, nextRequestAtMs);
            nextRequestAtMs = slot + REQUEST_GAP_MS;
            waitMs = slot - now;
        }
        if (waitMs > 0) {
            Thread.sleep(waitMs);
        }
    }

    private static Map<String, String> headers(final boolean post) {
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Cache-Control", "no-cache, no-store, must-revalidate");
        headers.put("Pragma", "no-cache");
        headers.put("Expires", "0");
        headers.put("X-Requested-With", "NetmirrorNewTV v1.0");
        headers.put("Accept", "application/json, text/plain, */*");
        headers.put("User-Agent", USER_AGENT);
        if (post) {
            headers.put("Lastep", "");
            headers.put("Usertoken", "");
        }
        return headers;
    }

    /** Adds the selected OTT catalogue; kept separate because headers() is static. */
    private Map<String, String> withCatalog(final Map<String, String> headers) {
        headers.put("Ott", catalog);
        return headers;
    }

    private String base(final Downloader downloader) throws Exception {
        final String cached = apiBase;
        if (cached != null) {
            return cached;
        }
        synchronized (BASE_LOCK) {
            if (apiBase != null) {
                return apiBase;
            }
            for (final String candidate : DOMAIN_CANDIDATES) {
                final String domain = candidate.startsWith("http")
                        ? candidate : new String(Base64.getDecoder().decode(candidate),
                        StandardCharsets.UTF_8);
                try {
                    final Response response = Http.get(downloader,
                            domain + "/checknewtv.php", withCatalog(headers(false)));
                    if (response.responseCode() < 200 || response.responseCode() >= 300) {
                        continue;
                    }
                    final JsonObject root = JsonParser.object().from(response.responseBody());
                    final String token = root.getString("token_hash", "");
                    if (token.isEmpty()) {
                        continue;
                    }
                    final String resolved = new String(Base64.getDecoder().decode(token),
                            StandardCharsets.UTF_8).trim();
                    if (Urls.https(resolved) != null) {
                        apiBase = resolved.endsWith("/")
                                ? resolved.substring(0, resolved.length() - 1) : resolved;
                        return apiBase;
                    }
                } catch (final Exception ignored) {
                    // try the next mirror
                }
            }
            apiBase = "https://tv.imgcdn.kim";
            return apiBase;
        }
    }

    private boolean isSeries(final JsonObject post) {
        if ("t".equalsIgnoreCase(post.getString("type", ""))) {
            return true;
        }
        final JsonArray episodes = post.getArray("episodes");
        if (episodes == null) {
            return false;
        }
        for (int i = 0; i < episodes.size(); i++) {
            if (episodes.get(i) instanceof JsonObject) {
                return true;
            }
        }
        return false;
    }

    private static long episodeDuration(final JsonObject show, final String episodeId) {
        final JsonArray episodes = show.getArray("episodes");
        if (episodes == null) {
            return 0;
        }
        for (int i = 0; i < episodes.size(); i++) {
            final Object raw = episodes.get(i);
            if (!(raw instanceof JsonObject)) {
                continue;
            }
            final JsonObject episode = (JsonObject) raw;
            if (episodeId.equals(episode.getString("id", ""))) {
                return infoDuration(episode);
            }
        }
        return 0;
    }

    private static long infoDuration(final JsonObject episode) {
        final JsonArray info = episode.getArray("info");
        if (info == null) {
            return 0;
        }
        for (int i = 0; i < info.size(); i++) {
            final String value = info.getString(i, "");
            if (value.matches("\\d+\\s*[hm]")) {
                return Text.runtimeSeconds(value);
            }
        }
        return 0;
    }

    private static String infoValue(final JsonObject episode, final String prefix) {
        final JsonArray info = episode.getArray("info");
        if (info == null) {
            return "";
        }
        for (int i = 0; i < info.size(); i++) {
            final String value = info.getString(i, "");
            if (value.startsWith(prefix)) {
                return value.substring(prefix.length()).trim();
            }
        }
        return "";
    }

    private static String poster(final String template, final String id) {
        if (template == null || template.trim().isEmpty()) {
            return null;
        }
        String value = template.trim();
        if (value.contains("------------------")) {
            value = value.replace("------------------", id);
        } else if (id != null && !id.isEmpty()) {
            value = value.endsWith("/") ? value + id + ".jpg" : value + "/" + id + ".jpg";
        }
        return Urls.https(value);
    }

    private static String errorOf(final JsonObject object, final String fallback) {
        final String error = object == null ? "" : object.getString("error", "");
        return error == null || error.trim().isEmpty() || "null".equalsIgnoreCase(error)
                ? fallback : error.trim();
    }

    private static String firstNonEmpty(final String... values) {
        for (final String value : values) {
            if (value != null && !value.trim().isEmpty() && !"null".equalsIgnoreCase(value)) {
                return value.trim();
            }
        }
        return "";
    }

    private static int integer(final String value, final int fallback) {
        try {
            return Integer.parseInt(value.trim().replaceAll("[^0-9]", ""));
        } catch (final NumberFormatException e) {
            return fallback;
        }
    }

    private static Map<String, JsonObject> lru(final int max) {
        return new LinkedHashMap<String, JsonObject>(max, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(final Map.Entry<String, JsonObject> eldest) {
                return size() > max;
            }
        };
    }

    /** The catalogue code is injected through this helper to keep headers() readable. */
    private Map<String, String> headersWithCatalog(final boolean post) {
        return withCatalog(headers(post));
    }
}
