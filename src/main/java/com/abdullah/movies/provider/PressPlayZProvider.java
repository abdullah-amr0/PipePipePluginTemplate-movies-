package com.abdullah.movies.provider;

import com.abdullah.movies.model.EpisodeRef;
import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.model.MediaItem;
import com.abdullah.movies.model.SeriesDetails;
import com.abdullah.movies.util.Html;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.Parallel;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * PressPlayZ (pressplayz.top): an English TMDB catalogue whose player is VidNext.
 *
 * <p>Search results are ordinary watch pages. A watch page hands the browser a VidNext
 * embed ({@code vidnext.pro/movie/{tmdb}} or {@code /tv/{tmdb}-{season}-{episode}}); the
 * VidNext stream API answers with an AES-256-GCM encrypted HLS master link and a subtitle
 * list. The HLS CDN requires {@code Referer: https://vidnext.pro/} on every request, so the
 * request headers are attached to each exposed stream and subtitle.</p>
 */
public final class PressPlayZProvider implements Provider {

    public static final String ID = "pressplay";
    public static final String DEFAULT_BASE = "https://pressplayz.top";

    private static final String VIDNEXT_KEY =
            "3a67e8866ae1d2bb9e81fe7f73315a56eb3bdf5e3e755c7554c8be6910aa6b13";
    private static final String VIDNEXT_ORIGIN = "https://vidnext.pro";
    private static final String VIDNEXT_REFERER = "https://vidnext.pro/";
    private static final byte[] LINK_KEY = hex(
            "79f8dd4e6917a0b9de2574f99db9d06ccbc18d2b7dc1bf1f3ca91c056987b4cf");

    private static final Pattern CARD_ANCHOR = Pattern.compile(
            "<a[^>]*href=\"(/watch/(?:movie|tv)-[^\"]+)\"[^>]*>\\s*<img([^>]*)>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern H3 = Pattern.compile(
            "<h3[^>]*>(.*?)</h3>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TYPE_SPAN = Pattern.compile(
            "<span>\\s*(TV Show|TV Series|TV|Series|Movie)\\s*</span>",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern YEAR_SPAN = Pattern.compile(
            "<span>\\s*(19\\d{2}|20\\d{2})\\s*</span>");
    private static final Pattern TITLE_TAG = Pattern.compile(
            "<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern WATCH_TITLE = Pattern.compile(
            "Watch\\s+(.*?)\\s*\\((19\\d{2}|20\\d{2})\\)\\s+Online Free",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SEASON_EPISODE_TAG = Pattern.compile(
            "\\s+S(\\d{1,2})E(\\d{1,3})\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WATCH_PLAYER_IFRAME = Pattern.compile(
            "<iframe[^>]*id=\"player-video\"[^>]*\\bsrc=\"([^\"]+)\"",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern OG_IMAGE = Pattern.compile(
            "<meta[^>]*property=\"og:image\"[^>]*content=\"([^\"]+)\"",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern META_DESCRIPTION = Pattern.compile(
            "<meta[^>]*name=\"description\"[^>]*content=\"([^\"]*)\"",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern VIDNEXT_EMBED = Pattern.compile(
            "https?://vidnext\\.pro/(movie|tv)/(\\d+)(?:-(\\d+)-(\\d+)|/(\\d+)/(\\d+))?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ISLAND_TAG = Pattern.compile(
            "<astro-island[^>]*component-export=\"%s\"[^>]*>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern PROPS_ATTR = Pattern.compile(
            "\\sprops=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private final String baseUrl;

    public PressPlayZProvider(final String baseUrl) {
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
        return "PressPlayZ";
    }

    @Override
    public List<MediaItem> search(final Downloader downloader, final String rawQuery)
            throws Exception {
        final String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) {
            return Collections.emptyList();
        }
        final String url = baseUrl + "/explore?q=" + Urls.encode(query);
        final Response response = Http.get(downloader, url, pageHeaders(null));
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new IllegalStateException("تعذّر البحث في PressPlayZ (HTTP "
                    + response.responseCode() + ").");
        }
        final String html = response.responseBody();
        if (html == null || html.trim().isEmpty()) {
            throw new IllegalStateException("لم يُرجع PressPlayZ أي نتائج بحث.");
        }
        final List<MediaItem> items = new ArrayList<>();
        final Set<String> seen = new LinkedHashSet<>();
        final List<int[]> ranges = new ArrayList<>();
        final List<String> hrefs = new ArrayList<>();
        final List<String> images = new ArrayList<>();
        final Matcher anchors = CARD_ANCHOR.matcher(html);
        while (anchors.find()) {
            ranges.add(new int[]{anchors.start(), anchors.end()});
            hrefs.add(anchors.group(1));
            images.add(anchors.group(2));
        }
        for (int i = 0; i < hrefs.size(); i++) {
            final String href = Urls.resolve(baseUrl + "/", Html.decode(hrefs.get(i)));
            if (href == null || !seen.add(href)) {
                continue;
            }
            final String imgAttrs = images.get(i);
            final String alt = Text.clean(Html.attr(imgAttrs, "alt"));
            final String poster = Html.absolute(baseUrl + "/", Html.attr(imgAttrs, "src"));
            final int anchorEnd = ranges.get(i)[1];
            final int chunkEnd = i + 1 < ranges.size()
                    ? Math.min(ranges.get(i + 1)[0], anchorEnd + 3000)
                    : Math.min(html.length(), anchorEnd + 3000);
            final String chunk = html.substring(anchorEnd, Math.max(anchorEnd, chunkEnd));
            String title = alt;
            final Matcher h3 = H3.matcher(chunk);
            if (h3.find()) {
                final String text = Html.text(h3.group(1));
                if (!text.isEmpty()) {
                    title = text;
                }
            }
            if (title.isEmpty() || !matchesQuery(title, query)) {
                continue;
            }
            String year = "";
            final Matcher ym = YEAR_SPAN.matcher(chunk);
            if (ym.find()) {
                year = ym.group(1);
            }
            String type = "";
            final Matcher tm = TYPE_SPAN.matcher(chunk);
            if (tm.find()) {
                type = tm.group(1).toLowerCase(Locale.ROOT);
            }
            final boolean series = href.contains("/watch/tv-") || type.contains("tv")
                    || type.contains("series");
            items.add(new MediaItem(id(), href, Text.clean(title), poster, year,
                    series ? MediaItem.SERIES : MediaItem.MOVIE, null));
        }
        return items;
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) throws Exception {
        final String pageUrl = Urls.https(mediaId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط PressPlayZ غير صالح.");
        }
        final Response response = Http.get(downloader, pageUrl, pageHeaders(null));
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new IllegalStateException("تعذّر فتح صفحة PressPlayZ (HTTP "
                    + response.responseCode() + ").");
        }
        final String html = response.responseBody();
        if (html == null || html.trim().isEmpty()) {
            throw new IllegalStateException("صفحة PressPlayZ فارغة.");
        }
        final boolean episodePage = pageUrl.contains("/watch/tv-")
                || Pattern.compile("[?&]season=").matcher(pageUrl).find();

        String embedUrl = null;
        final Matcher iframe = WATCH_PLAYER_IFRAME.matcher(html);
        if (iframe.find()) {
            final String src = Html.absolute(pageUrl, iframe.group(1));
            if (src != null && src.contains("vidnext.pro/")) {
                embedUrl = src;
            }
        }
        if (embedUrl == null) {
            final Matcher direct = Pattern.compile(
                    "https?://vidnext\\.pro/(?:movie|tv)/[^\"&<>\\\\]+",
                    Pattern.CASE_INSENSITIVE).matcher(Html.decode(html));
            if (direct.find()) {
                embedUrl = direct.group();
            }
        }
        if (embedUrl == null) {
            throw new IllegalStateException(
                    "لا يوجد مشغّل VidNext متاح لهذا العنصر على PressPlayZ.");
        }

        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();

        String title = "";
        String year = "";
        final Matcher titleTag = TITLE_TAG.matcher(html);
        if (titleTag.find()) {
            final String rawTitle = Html.text(titleTag.group(1));
            final Matcher watch = WATCH_TITLE.matcher(rawTitle);
            if (watch.find()) {
                title = watch.group(1).trim();
                year = watch.group(2);
            }
        }
        if (episodePage) {
            title = SEASON_EPISODE_TAG.matcher(title).replaceFirst("").trim();
        }
        if (title.isEmpty()) {
            title = Text.empty(titleHint) ? "" : titleHint.trim();
        }
        details.title = title;
        if (!Text.empty(titleHint) && episodePage) {
            final String hint = titleHint.trim();
            if (!hint.isEmpty()) {
                details.title = hint;
            }
        }
        final Matcher og = OG_IMAGE.matcher(html);
        if (og.find()) {
            details.poster = Urls.https(Html.decode(og.group(1)));
        }
        details.description = description(html, title, year);

        final String apiUrl;
        final String subsUrl;
        final Matcher embed = VIDNEXT_EMBED.matcher(embedUrl);
        if (!embed.find()) {
            throw new IllegalStateException("تعذّر قراءة رابط مشغّل VidNext من PressPlayZ.");
        }
        final String apiBase = "https://vidnext.pro/api/stream/v1";
        if ("tv".equalsIgnoreCase(embed.group(1))) {
            String season = embed.group(3);
            String episode = embed.group(4);
            if (season == null) {
                season = embed.group(5);
                episode = embed.group(6);
            }
            if (season == null || episode == null) {
                throw new IllegalStateException("رابط حلقة VidNext غير مكتمل.");
            }
            apiUrl = apiBase + "/tv/" + embed.group(2) + "/" + season + "/" + episode;
            subsUrl = apiBase + "/subtitles/tv/" + embed.group(2) + "/" + season
                    + "/" + episode;
        } else {
            apiUrl = apiBase + "/movie/" + embed.group(2);
            subsUrl = apiBase + "/subtitles/movie/" + embed.group(2);
        }

        final Future<List<SubtitlesStream>> subsFuture = Parallel.submit(
                () -> fetchSubtitles(downloader, subsUrl));
        final String json = vidnextBody(downloader, apiUrl);
        final JsonObject body;
        try {
            body = JsonParser.object().from(json);
        } catch (final Exception e) {
            throw new IllegalStateException("رد VidNext غير مفهوم من PressPlayZ.");
        }
        if (!body.getBoolean("result", false)) {
            final String message = body.getString("message", "");
            throw new IllegalStateException(Text.empty(message)
                    ? "PressPlayZ لا يوفّر سيرفر VidNext لهذا العنصر حاليًا."
                    : "PressPlayZ: " + message);
        }
        final JsonArray sources = body.getArray("sources");
        if (sources == null || sources.isEmpty()) {
            throw new IllegalStateException("PressPlayZ لا يوفّر سيرفر VidNext لهذا العنصر حاليًا.");
        }

        final Map<String, String> streamHeaders = new LinkedHashMap<>();
        streamHeaders.put("Referer", VIDNEXT_REFERER);
        final Set<String> seenUrls = new HashSet<>();
        int index = 0;
        for (int i = 0; i < sources.size(); i++) {
            final Object rawSource = sources.get(i);
            if (!(rawSource instanceof JsonObject)) {
                continue;
            }
            final JsonObject source = (JsonObject) rawSource;
            String streamUrl = null;
            final String link = source.getString("link", "");
            if (!Text.empty(link)) {
                streamUrl = decryptLink(link);
            }
            if (Text.empty(streamUrl)) {
                streamUrl = Urls.https(source.getString("url", ""));
            }
            if (Text.empty(streamUrl) || !seenUrls.add(streamUrl)) {
                continue;
            }
            if (HlsExposure.looksLikeHls(streamUrl)) {
                if (HlsExposure.expose(downloader, streamUrl, streamHeaders,
                        index == 0 ? "VidNext" : "VidNext " + (index + 1), details)) {
                    index++;
                    continue;
                }
            }
            if (details.videoStreams.isEmpty() && Text.empty(details.hlsUrl)) {
                details.hlsUrl = streamUrl;
                details.manifestHeaders = streamHeaders;
            }
            index++;
        }

        final List<SubtitlesStream> subs = Parallel.getQuietly(subsFuture, 12000,
                Collections.<SubtitlesStream>emptyList());
        if (subs != null) {
            details.subtitles.addAll(subs);
        }

        if (details.videoStreams.isEmpty() && Text.empty(details.hlsUrl)) {
            throw new IllegalStateException(
                    "لم يُرجع PressPlayZ ملفًا قابلًا للتشغيل. حاول لاحقًا.");
        }
        return details;
    }

    @Override
    public SeriesDetails series(final Downloader downloader, final String seriesId,
                                final String titleHint) throws Exception {
        final String pageUrl = Urls.https(seriesId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط مسلسل PressPlayZ غير صالح.");
        }
        final Response response = Http.get(downloader, pageUrl, pageHeaders(null));
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new IllegalStateException("تعذّر فتح صفحة المسلسل على PressPlayZ (HTTP "
                    + response.responseCode() + ").");
        }
        final String html = response.responseBody();
        if (html == null || html.trim().isEmpty()) {
            throw new IllegalStateException("صفحة المسلسل على PressPlayZ فارغة.");
        }
        final SeriesDetails details = new SeriesDetails();
        details.uploader = displayName();
        details.title = Text.empty(titleHint) ? "" : titleHint.trim();

        final JsonObject props = islandProps(html, "TVShowPlayer");
        final JsonObject result = props == null ? null : unwrapObject(props.getArray("result"));
        if (result != null) {
            final String name = plainString(result.getArray("name"));
            if (!name.isEmpty()) {
                details.title = name;
            }
            details.description = clip(plainString(result.getArray("overview")));
            final String posterPath = plainString(result.getArray("poster_path"));
            if (!Text.empty(posterPath)) {
                details.poster = Urls.https("https://image.tmdb.org/t/p/w500" + posterPath);
            }
            final JsonArray seasonList = unwrapList(result.getArray("seasons"));
            if (seasonList != null) {
                final List<Integer> seasonNumbers = new ArrayList<>();
                for (int i = 0; i < seasonList.size(); i++) {
                    final Object raw = seasonList.get(i);
                    if (!(raw instanceof JsonArray)) {
                        continue;
                    }
                    final JsonObject season = unwrapObject((JsonArray) raw);
                    if (season == null) {
                        continue;
                    }
                    final int number = plainInt(season.getArray("season_number"), 0);
                    if (number > 0) {
                        seasonNumbers.add(number);
                    }
                }
                addSeasonEpisodes(downloader, pageUrl, seasonNumbers, details);
            }
        }
        if (Text.empty(details.title)) {
            final Matcher tag = TITLE_TAG.matcher(html);
            if (tag.find()) {
                details.title = Html.text(tag.group(1));
            }
        }
        if (Text.empty(details.poster)) {
            final Matcher og = OG_IMAGE.matcher(html);
            if (og.find()) {
                details.poster = Urls.https(Html.decode(og.group(1)));
            }
        }
        if (details.episodes.isEmpty()) {
            // The page may embed only the current season; the default page is season 1.
            addSeasonEpisodes(downloader, pageUrl, Collections.singletonList(1), details);
        }
        if (details.episodes.isEmpty()) {
            throw new IllegalStateException(
                    "لم يتم العثور على حلقات لهذا المسلسل على PressPlayZ.");
        }
        Collections.sort(details.episodes, (a, b) -> {
            if (a.season != b.season) {
                return Integer.compare(a.season, b.season);
            }
            return Integer.compare(a.episode, b.episode);
        });
        return details;
    }

    private void addSeasonEpisodes(final Downloader downloader, final String pageUrl,
                                   final List<Integer> seasons, final SeriesDetails details) {
        if (seasons.isEmpty()) {
            return;
        }
        final Set<String> seen = new LinkedHashSet<>();
        for (final EpisodeRef existing : details.episodes) {
            seen.add(existing.season + ":" + existing.episode);
        }
        final int limit = Math.min(seasons.size(), 30);
        final List<Future<List<EpisodeRef>>> futures = new ArrayList<>();
        for (int i = 0; i < limit; i++) {
            final int season = seasons.get(i);
            final String seasonUrl = pageUrl + (pageUrl.contains("?") ? "&" : "?")
                    + "season=" + season + "&episode=1";
            futures.add(Parallel.submit(() -> seasonEpisodes(downloader, seasonUrl, season)));
        }
        for (final Future<List<EpisodeRef>> future : futures) {
            final List<EpisodeRef> episodes = Parallel.getQuietly(future, 20000,
                    Collections.<EpisodeRef>emptyList());
            for (final EpisodeRef ep : episodes) {
                final String key = ep.season + ":" + ep.episode;
                if (seen.add(key)) {
                    details.episodes.add(ep);
                }
            }
        }
    }

    private List<EpisodeRef> seasonEpisodes(final Downloader downloader, final String seasonUrl,
                                            final int season) {
        final List<EpisodeRef> episodes = new ArrayList<>();
        try {
            final Response response = Http.get(downloader, seasonUrl, pageHeaders(null));
            if (response.responseCode() < 200 || response.responseCode() >= 300) {
                return episodes;
            }
            final String html = response.responseBody();
            final JsonObject props = islandProps(html, "TVShowPlayer");
            if (props == null) {
                return episodes;
            }
            final JsonObject seasonDetails = unwrapObject(props.getArray("seasonDetails"));
            if (seasonDetails == null) {
                return episodes;
            }
            final JsonArray list = unwrapList(seasonDetails.getArray("episodes"));
            if (list == null) {
                return episodes;
            }
            for (int i = 0; i < list.size(); i++) {
                final Object raw = list.get(i);
                if (!(raw instanceof JsonArray)) {
                    continue;
                }
                final JsonObject ep = unwrapObject((JsonArray) raw);
                if (ep == null) {
                    continue;
                }
                final int number = plainInt(ep.getArray("episode_number"), 0);
                if (number <= 0) {
                    continue;
                }
                final int seasonNumber = plainInt(ep.getArray("season_number"), season);
                final String name = plainString(ep.getArray("name"));
                final String still = plainString(ep.getArray("still_path"));
                final String epUrl = seasonUrl.replaceAll("(&|\\?)episode=\\d+", "$1episode="
                        + number);
                final String poster = Text.empty(still) ? null
                        : Urls.https("https://image.tmdb.org/t/p/w500" + still);
                episodes.add(new EpisodeRef(epUrl, seasonUrl, Text.clean(name), poster,
                        seasonNumber > 0 ? seasonNumber : season, number, 0));
            }
        } catch (final Exception ignored) {
            // this season is skipped; the rest still play
        }
        return episodes;
    }

    // ------------------------------------------------------------------
    // VidNext API
    // ------------------------------------------------------------------

    private static String vidnextBody(final Downloader downloader, final String url)
            throws Exception {
        final Response response = Http.get(downloader, url, vidnextHeaders());
        if (response.responseCode() == 404) {
            throw new IllegalStateException(
                    "PressPlayZ لا يوفّر سيرفر VidNext لهذا العنصر حاليًا.");
        }
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new IllegalStateException("تعذّر الاتصال بسيرفر VidNext (HTTP "
                    + response.responseCode() + ").");
        }
        final String body = response.responseBody();
        if (body == null || body.trim().isEmpty()) {
            throw new IllegalStateException("لم يُرجع VidNext أي بيانات.");
        }
        return body;
    }

    private static Map<String, String> vidnextHeaders() {
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json, text/plain, */*");
        headers.put("Origin", VIDNEXT_ORIGIN);
        headers.put("Referer", VIDNEXT_REFERER);
        headers.put("x-player-key", VIDNEXT_KEY);
        return headers;
    }

    private static List<SubtitlesStream> fetchSubtitles(final Downloader downloader,
                                                        final String url) {
        final List<SubtitlesStream> subs = new ArrayList<>();
        try {
            final Response response = Http.get(downloader, url, vidnextHeaders());
            if (response.responseCode() < 200 || response.responseCode() >= 300) {
                return subs;
            }
            final JsonObject body = JsonParser.object().from(response.responseBody());
            final JsonArray tracks = body.getArray("tracks");
            if (tracks == null || tracks.isEmpty()) {
                return subs;
            }
            final Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Accept", "*/*");
            headers.put("Origin", VIDNEXT_ORIGIN);
            headers.put("Referer", VIDNEXT_REFERER);
            headers.put("x-player-key", VIDNEXT_KEY);
            final Set<String> seen = new HashSet<>();
            int index = 0;
            for (int i = 0; i < tracks.size(); i++) {
                final Object raw = tracks.get(i);
                if (!(raw instanceof JsonObject)) {
                    continue;
                }
                final JsonObject track = (JsonObject) raw;
                String src = track.getString("src", "");
                if (Text.empty(src)) {
                    continue;
                }
                final String subUrl;
                if (src.startsWith("http://") || src.startsWith("https://")) {
                    subUrl = Urls.https(src);
                } else if (src.startsWith("/")) {
                    subUrl = Urls.https(VIDNEXT_ORIGIN + src);
                } else {
                    subUrl = Urls.https(VIDNEXT_ORIGIN + "/api/stream/" + src);
                }
                if (subUrl == null || !seen.add(subUrl)) {
                    continue;
                }
                final String locale = subtitleLocale(track.getString("language", ""));
                try {
                    final SubtitlesStream.Builder builder = new SubtitlesStream.Builder()
                            .setId("ppz_sub_" + index)
                            .setContent(subUrl, true)
                            .setMediaFormat(MediaFormat.VTT)
                            .setLanguageCode(locale)
                            .setAutoGenerated(false)
                            .setRequestHeaders(headers);
                    subs.add(builder.build());
                    index++;
                } catch (final Exception ignored) {
                    // skip an unusual language tag, keep the rest
                }
            }
        } catch (final Exception ignored) {
            // subtitles are optional
        }
        return subs;
    }

    private static String subtitleLocale(final String raw) {
        String code = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT)
                .replace('_', '-');
        final int dash = code.indexOf('-');
        if (dash > 0) {
            code = code.substring(0, dash);
        }
        if (code.matches("[a-z]{2,3}")) {
            return code;
        }
        return "und";
    }

    private static String decryptLink(final String link) {
        try {
            String value = link.trim().replace('-', '+').replace('_', '/');
            while (value.length() % 4 != 0) {
                value += "=";
            }
            final byte[] raw = Base64.getDecoder().decode(value);
            if (raw.length <= 12) {
                return null;
            }
            final byte[] iv = Arrays.copyOfRange(raw, 0, 12);
            final byte[] ciphertext = Arrays.copyOfRange(raw, 12, raw.length);
            final Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(LINK_KEY, "AES"),
                    new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8).trim();
        } catch (final Exception e) {
            return null;
        }
    }

    private static byte[] hex(final String value) {
        final byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Page parsing
    // ------------------------------------------------------------------

    private Map<String, String> pageHeaders(final String referer) {
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept",
                "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        headers.put("Accept-Language", "en-US,en;q=0.9,ar;q=0.8");
        if (referer != null) {
            headers.put("Referer", referer);
        }
        return headers;
    }

    private static JsonObject islandProps(final String html, final String exportName) {
        if (html == null) {
            return null;
        }
        final Matcher tag = Pattern.compile(String.format(ISLAND_TAG.pattern(),
                        Pattern.quote(exportName)), Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
                .matcher(html);
        while (tag.find()) {
            final Matcher props = PROPS_ATTR.matcher(tag.group());
            if (!props.find()) {
                continue;
            }
            try {
                return JsonParser.object().from(Html.decode(props.group(1)));
            } catch (final Exception ignored) {
                // try the next island with the same export
            }
        }
        return null;
    }

    private static JsonObject unwrapObject(final JsonArray value) {
        if (value == null || value.size() < 2) {
            return null;
        }
        final int tag = value.getInt(0, -1);
        if (tag != 0) {
            return null;
        }
        final Object inner = value.get(1);
        return inner instanceof JsonObject ? (JsonObject) inner : null;
    }

    private static JsonArray unwrapList(final JsonArray value) {
        if (value == null || value.size() < 2) {
            return null;
        }
        final int tag = value.getInt(0, -1);
        if (tag != 1) {
            return null;
        }
        final Object inner = value.get(1);
        return inner instanceof JsonArray ? (JsonArray) inner : null;
    }

    private static String plainString(final JsonArray value) {
        if (value == null || value.size() < 2 || value.getInt(0, -1) != 0) {
            return "";
        }
        final Object inner = value.get(1);
        return inner == null || inner instanceof JsonObject || inner instanceof JsonArray
                ? "" : String.valueOf(inner);
    }

    private static int plainInt(final JsonArray value, final int fallback) {
        if (value == null || value.size() < 2 || value.getInt(0, -1) != 0) {
            return fallback;
        }
        final Object inner = value.get(1);
        if (inner instanceof Number) {
            return ((Number) inner).intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(inner));
        } catch (final Exception e) {
            return fallback;
        }
    }

    private static String description(final String html, final String title,
                                      final String year) {
        String value = "";
        final Matcher meta = META_DESCRIPTION.matcher(html);
        if (meta.find()) {
            value = Html.text(meta.group(1));
        }
        if (!value.isEmpty()) {
            final int footer = value.indexOf(" on PressPlayZ.");
            if (footer > 0) {
                value = value.substring(footer + " on PressPlayZ.".length()).trim();
            } else if (value.startsWith("Watch ")) {
                final int period = value.indexOf(". ");
                if (period > 0 && period < 160) {
                    value = value.substring(period + 2).trim();
                }
            }
        }
        return clip(value);
    }

    private static String clip(final String value) {
        final String clean = Text.clean(value);
        return clean.length() > 500 ? clean.substring(0, 500).trim() : clean;
    }

    /** Drops TMDB fuzzy hits such as "Anatomy of a Fall" for the query "dune". */
    private static boolean matchesQuery(final String title, final String query) {
        final String t = normalize(title);
        final String q = normalize(query);
        if (q.isEmpty()) {
            return true;
        }
        if (t.contains(q)) {
            return true;
        }
        boolean hasLong = false;
        final String[] tokens = q.split("[^\\p{L}\\p{N}]+");
        for (final String token : tokens) {
            if (token.length() >= 4) {
                hasLong = true;
                if (t.contains(token)) {
                    return true;
                }
            }
        }
        if (hasLong) {
            return false;
        }
        for (final String token : tokens) {
            if (token.length() >= 2 && t.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(final String raw) {
        if (raw == null) {
            return "";
        }
        return raw.toLowerCase(Locale.ROOT)
                .replaceAll("[\\u064B-\\u065F\\u0670]", "")
                .replaceAll("[\\p{Punct}]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }
}
