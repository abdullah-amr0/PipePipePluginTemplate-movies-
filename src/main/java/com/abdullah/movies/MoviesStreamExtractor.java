package com.abdullah.movies;

import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.provider.Provider;
import com.abdullah.movies.util.Cache;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.Parallel;
import com.abdullah.movies.util.Resolutions;
import com.abdullah.movies.util.Text;
import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.linkhandler.LinkHandler;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.Description;
import org.schabi.newpipe.extractor.stream.StreamExtractor;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MoviesHub stream extractor.
 *
 * <p>Contract expected from the backend ({@code GET /movie/{tmdbId}}):</p>
 * <pre>
 * {
 *   "title": "...", "description": "...", "poster": "https://...",
 *   "duration": 5820,                       // seconds, optional but recommended
 *   "streams": [
 *     {"url": "https://...", "quality": "1080p",
 *      "format": "mp4", "type": "progressive"},          // type optional
 *     {"url": "https://.../master.m3u8", "type": "hls_master"} // master playlist
 *   ],
 *   "subtitles": [
 *     {"url": "https://...", "lang": "ar", "format": "srt"}   // format optional
 *   ]
 * }
 * </pre>
 *
 * <p>Important: this extractor never throws for backend/network problems. It stores a
 * user-facing message in {@link #getErrorMessage()} and returns empty stream lists. The
 * extractor pipeline (see {@code StreamInfo}) turns that combination into a
 * {@code ContentNotAvailableException} carrying this message, instead of a generic
 * "could not fetch" failure screen.</p>
 */
public class MoviesStreamExtractor extends StreamExtractor {

    private static final Pattern RESOLUTION_PATTERN = Pattern.compile("(\\d{3,4})");
    private static final Pattern URL_QUALITY_PATTERN = Pattern.compile("(?i)(\\d{3,4})p");
    private static final Map<String, String> ISO3_TO_ISO1 = buildIso3ToIso1();

    private JsonObject data;
    private String errorMessage;
    private String hlsUrl = "";
    private boolean hlsMasterSelected;

    private String titleOverride;
    private String descriptionOverride;
    private String posterOverride;
    private String uploaderOverride;
    private long lengthOverride;
    private Map<String, String> manifestHeaders;
    private String providerError;

    private final List<VideoStream> videoStreams = new ArrayList<>();
    private final List<AudioStream> audioStreams = new ArrayList<>();
    private final List<SubtitlesStream> subtitles = new ArrayList<>();

    public MoviesStreamExtractor(final StreamingService service, final LinkHandler linkHandler) {
        super(service, linkHandler);
    }

    @Override
    public void onFetchPage(final Downloader downloader) throws ParsingException {
        resetState();
        if (SourceUrls.isSourceUrl(getUrl())) {
            loadSource(downloader);
        } else {
            loadLegacy(downloader);
        }
        exposeHlsStream();
        sanitizeVideoResolutions();
        Collections.sort(videoStreams, (a, b) -> Integer.compare(heightOf(b), heightOf(a)));
    }

    /**
     * Replaces every non-numeric resolution label (Auto, Unknown, empty, ...) with a numeric
     * one. PipePipe's quality comparator parses resolutions with Integer.parseInt and returns
     * an inconsistent result on parse failure, which makes TimSort crash with
     * "Comparison method violates its general contract!".
     */
    private void sanitizeVideoResolutions() {
        for (int i = 0; i < videoStreams.size(); i++) {
            final VideoStream video = videoStreams.get(i);
            final String safe = Resolutions.safe(video.getResolution(), video.getHeight(),
                    video.getContent());
            if (safe.equals(video.getResolution())) {
                continue;
            }
            try {
                final String codec = Text.clean(video.getCodec());
                final VideoStream.Builder builder = new VideoStream.Builder()
                        .setId(video.getId())
                        .setContent(video.getContent(), video.isUrl())
                        .setMediaFormat(video.getFormat() == null
                                ? MediaFormat.MPEG_4 : video.getFormat())
                        .setDeliveryMethod(video.getDeliveryMethod())
                        .setIsVideoOnly(video.isVideoOnly())
                        .setResolution(safe)
                        .setCodec(codec.isEmpty() ? "mp4" : codec);
                if (video.getBitrate() > 0) {
                    builder.setBitrate(video.getBitrate());
                }
                if (video.getWidth() > 0) {
                    builder.setWidth(video.getWidth());
                }
                if (video.getHeight() > 0) {
                    builder.setHeight(video.getHeight());
                }
                if (video.getFps() > 0) {
                    builder.setFps(video.getFps());
                }
                if (!Text.empty(video.getManifestUrl())) {
                    builder.setManifestUrl(video.getManifestUrl());
                }
                if (!Text.empty(video.getAudioTrackId())) {
                    builder.setAudioTrackId(video.getAudioTrackId());
                }
                if (!Text.empty(video.getAudioTrackName())) {
                    builder.setAudioTrackName(video.getAudioTrackName());
                }
                if (!Text.empty(video.getAudioLocale())) {
                    builder.setAudioLocale(video.getAudioLocale());
                }
                final Map<String, String> headers = video.getRequestHeaders();
                if (headers != null && !headers.isEmpty()) {
                    builder.setRequestHeaders(headers);
                }
                videoStreams.set(i, builder.build());
            } catch (final Exception ignored) {
                // drop only a video stream that cannot be rebuilt with a safe label
                videoStreams.remove(i--);
            }
        }
    }

    /**
     * PipePipe only reads {@code getHlsUrl()} for live streams. For VOD the master playlist
     * must also be offered as an HLS {@link VideoStream}, otherwise the player has no source.
     */
    private void exposeHlsStream() {
        if (hlsUrl.isEmpty()) {
            return;
        }
        for (final VideoStream stream : videoStreams) {
            if (hlsUrl.equals(stream.getContent())) {
                return;
            }
        }
        try {
            final VideoStream.Builder builder = new VideoStream.Builder()
                    .setId("hls")
                    .setContent(hlsUrl, true)
                    .setIsVideoOnly(false)
                    .setResolution(Resolutions.safe(null, 0, hlsUrl))
                    .setDeliveryMethod(DeliveryMethod.HLS);
            if (manifestHeaders != null && !manifestHeaders.isEmpty()) {
                builder.setRequestHeaders(manifestHeaders);
            }
            videoStreams.add(builder.build());
        } catch (final Exception ignored) {
            // Keep the manifest URL: live playback and downloads still use it.
        }
    }

    private void loadLegacy(final Downloader downloader) {
        final Response response;
        try {
            response = downloader.get(getUrl());
        } catch (final Exception e) {
            errorMessage = "تعذّر الوصول إلى خادم MoviesHub. تحقق من اتصالك ثم حاول مجددًا.";
            return;
        }

        final int statusCode = response.responseCode();
        if (statusCode < 200 || statusCode >= 300) {
            errorMessage = "أعاد خادم MoviesHub خطأ HTTP " + statusCode + ".";
            return;
        }

        try {
            data = JsonParser.object().from(response.responseBody());
        } catch (final Exception e) {
            errorMessage = "أعاد خادم MoviesHub استجابة غير صالحة.";
            return;
        }

        final String backendError = string(data, "error");
        if (backendError != null && !backendError.trim().isEmpty()) {
            errorMessage = backendError.trim();
            return;
        }

        parseStreams(data.getArray("streams"));
        parseSubtitles(data.getArray("subtitles"));
    }

    private void loadSource(final Downloader downloader) {
        final List<SourceUrls.Ref> refs;
        try {
            refs = SourceUrls.parseStream(getUrl());
        } catch (final Exception e) {
            providerError = "رابط هذا العنصر غير صالح. ابحث عنه من جديد.";
            return;
        }

        final MoviesService service = getService() instanceof MoviesService
                ? (MoviesService) getService() : null;
        if (service == null) {
            providerError = "خدمة MoviesHub غير متاحة.";
            return;
        }

        final List<Future<SourceMerger.Loaded>> futures = new ArrayList<>();
        final List<Provider> futureProviders = new ArrayList<>();
        for (final SourceUrls.Ref ref : refs) {
            final Provider provider = service.getProvider(ref.providerId);
            if (provider == null) {
                continue;
            }
            futureProviders.add(provider);
            final SourceUrls.Ref fRef = ref;
            futures.add(Parallel.submit(() -> {
                final String cacheKey = "load|" + provider.id() + "|" + fRef.id + "|"
                        + (fRef.seriesId == null ? "" : fRef.seriesId)
                        + "|" + (fRef.title == null ? "" : fRef.title);
                final MediaDetails details = Cache.getOrLoad(cacheKey, 5 * 60 * 1000L,
                        () -> provider.load(downloader, fRef.id, fRef.seriesId, fRef.title));
                return new SourceMerger.Loaded(fRef, provider, details);
            }));
        }

        if (futures.isEmpty()) {
            providerError = "هذا المصدر غير مفعّل. فعّله من إعدادات إضافة MoviesHub.";
            return;
        }

        final List<SourceMerger.Loaded> loaded = new ArrayList<>();
        String firstFailure = null;
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        for (int i = 0; i < futures.size(); i++) {
            try {
                final long remaining = Math.max(1000L, deadline - System.nanoTime());
                final SourceMerger.Loaded part = futures.get(i).get(remaining,
                        TimeUnit.NANOSECONDS);
                if (part != null && part.details != null) {
                    loaded.add(part);
                }
            } catch (final TimeoutException e) {
                futures.get(i).cancel(true);
                if (firstFailure == null) {
                    firstFailure = futureProviders.get(i).displayName()
                            + " لم يستجب في الوقت المناسب.";
                }
            } catch (final ExecutionException e) {
                if (firstFailure == null) {
                    firstFailure = messageOf(e.getCause());
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                if (firstFailure == null) {
                    firstFailure = "تم إيقاف تحميل العنصر.";
                }
                break;
            }
        }

        if (loaded.isEmpty()) {
            providerError = firstFailure != null ? firstFailure
                    : "لم يُرجع أي سيرفر مدعوم ملفًا قابلًا للتشغيل لهذا العنصر.";
            return;
        }

        final SourceMerger.Result merged = SourceMerger.merge(loaded);
        titleOverride = merged.title;
        descriptionOverride = merged.description;
        posterOverride = merged.poster;
        uploaderOverride = merged.uploader;
        lengthOverride = merged.durationSeconds;
        hlsUrl = "";
        manifestHeaders = null;
        videoStreams.addAll(merged.videoStreams);
        audioStreams.addAll(merged.audioStreams);
        subtitles.addAll(merged.subtitles);

        if (videoStreams.isEmpty() && hlsUrl.isEmpty()) {
            providerError = "لم يُرجع أي سيرفر مدعوم ملفًا قابلًا للتشغيل لهذا العنصر.";
        }
    }

    // ---------------------------------------------------------------------
    // Parsing
    // ---------------------------------------------------------------------

    private void parseStreams(final JsonArray array) {
        if (array == null) {
            return;
        }

        final Set<String> seenUrls = new LinkedHashSet<>();
        for (int i = 0; i < array.size(); i++) {
            final Object raw = array.get(i);
            if (!(raw instanceof JsonObject)) {
                continue;
            }
            final JsonObject stream = (JsonObject) raw;

            final String url = normalizeHttpsUrl(string(stream, "url"));
            if (url == null || !seenUrls.add(url)) {
                continue;
            }

            if (isHlsUrl(url)) {
                final boolean master = isMasterPlaylist(stream, url);
                // Prefer a real master playlist; otherwise keep the first variant.
                if (hlsUrl.isEmpty() || (master && !hlsMasterSelected)) {
                    hlsUrl = url;
                    hlsMasterSelected = master;
                }
                continue;
            }

            final String quality = normalizeQuality(string(stream, "quality"), url);
            final VideoStream.Builder builder = new VideoStream.Builder()
                    .setId("v" + i + "_" + (quality.isEmpty() ? "unknown" : quality))
                    .setContent(url, true)
                    .setIsVideoOnly(false)
                    .setResolution(quality)
                    .setMediaFormat(detectVideoFormat(string(stream, "format"), url));

            try {
                videoStreams.add(builder.build());
            } catch (final Exception ignored) {
                // Malformed single entry: skip it instead of failing the whole movie.
            }
        }

        Collections.sort(videoStreams,
                (a, b) -> Integer.compare(heightOf(b), heightOf(a)));
    }

    private void parseSubtitles(final JsonArray array) {
        if (array == null) {
            return;
        }

        final Set<String> seen = new HashSet<>();
        for (int i = 0; i < array.size(); i++) {
            final Object raw = array.get(i);
            if (!(raw instanceof JsonObject)) {
                continue;
            }
            final JsonObject subtitle = (JsonObject) raw;

            final String url = normalizeHttpsUrl(string(subtitle, "url"));
            final String language = normalizeLanguage(string(subtitle, "lang"));
            if (url == null || language == null) {
                continue;
            }

            final MediaFormat format = detectSubtitleFormat(string(subtitle, "format"), url);
            if (!seen.add(language + "|" + format.getSuffix() + "|" + url)) {
                continue;
            }

            try {
                subtitles.add(new SubtitlesStream.Builder()
                        .setId("sub_" + language + "_" + format.getSuffix() + "_" + i)
                        .setContent(url, true)
                        .setMediaFormat(format)
                        .setLanguageCode(language)
                        .setAutoGenerated(false)
                        .build());
            } catch (final Exception ignored) {
                // Invalid language code or malformed subtitle: skip only this entry.
            }
        }

        Collections.sort(subtitles,
                (a, b) -> a.getLanguageTag().compareToIgnoreCase(b.getLanguageTag()));
    }

    // ---------------------------------------------------------------------
    // StreamExtractor API
    // ---------------------------------------------------------------------

    @Override
    public String getName() {
        if (titleOverride != null && !titleOverride.trim().isEmpty()) {
            return titleOverride.trim();
        }
        final String title = string(data, "title");
        return title == null || title.trim().isEmpty() ? "Movie" : title.trim();
    }

    @Override
    public Description getDescription() {
        if (descriptionOverride != null && !descriptionOverride.trim().isEmpty()) {
            return new Description(descriptionOverride.trim(), Description.PLAIN_TEXT);
        }
        final String description = string(data, "description");
        return description == null || description.trim().isEmpty()
                ? Description.EMPTY_DESCRIPTION
                : new Description(description, Description.PLAIN_TEXT);
    }

    @Override
    public String getThumbnailUrl() {
        if (posterOverride != null && !posterOverride.trim().isEmpty()) {
            return posterOverride.trim();
        }
        String poster = string(data, "poster");
        if (poster == null) {
            return "";
        }
        poster = poster.trim();
        if (poster.startsWith("//")) {
            return "https:" + poster;
        }
        if (poster.startsWith("/")) {
            return "https://image.tmdb.org/t/p/w500" + poster;
        }
        return poster.regionMatches(true, 0, "https://", 0, 8) ? poster : "";
    }

    @Override
    public long getLength() {
        return lengthOverride > 0 ? lengthOverride : parseDurationSeconds(data);
    }

    @Override
    public StreamType getStreamType() {
        return StreamType.VIDEO_STREAM;
    }

    @Override
    public String getHlsUrl() {
        return hlsUrl;
    }

    @Override
    public Map<String, String> getManifestRequestHeaders() throws ParsingException {
        return manifestHeaders == null ? Collections.emptyMap() : manifestHeaders;
    }

    @Override
    public String getDashMpdUrl() {
        return "";
    }

    @Override
    public List<VideoStream> getVideoStreams() {
        return new ArrayList<>(videoStreams);
    }

    @Override
    public List<VideoStream> getVideoOnlyStreams() {
        return Collections.emptyList();
    }

    /**
     * HLS audio renditions exposed by the providers. PipePipe merges the selected one with
     * the video-only HLS variant, which is what makes the audio-language menu work.
     */
    @Override
    public List<AudioStream> getAudioStreams() {
        return new ArrayList<>(audioStreams);
    }

    @Override
    public List<SubtitlesStream> getSubtitlesDefault() {
        return new ArrayList<>(subtitles);
    }

    @Override
    public List<SubtitlesStream> getSubtitles(final MediaFormat format) {
        if (format == null) {
            return new ArrayList<>(subtitles);
        }

        final List<SubtitlesStream> filtered = new ArrayList<>();
        for (final SubtitlesStream subtitle : subtitles) {
            if (format.getSuffix().equalsIgnoreCase(subtitle.getExtension())) {
                filtered.add(subtitle);
            }
        }
        return filtered;
    }

    @Override
    public String getErrorMessage() {
        if (providerError != null && !providerError.isEmpty()) {
            return providerError;
        }
        if (errorMessage != null && !errorMessage.isEmpty()) {
            return errorMessage;
        }
        if (videoStreams.isEmpty() && hlsUrl.isEmpty()) {
            return "لم يتم العثور على رابط تشغيل HTTPS لهذا العنصر.";
        }
        return null;
    }

    @Override
    public String getUploaderName() {
        if (uploaderOverride != null && !uploaderOverride.trim().isEmpty()) {
            return uploaderOverride.trim();
        }
        return "MoviesHub";
    }

    @Override
    public String getUploaderUrl() {
        return "";
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private void resetState() {
        data = null;
        errorMessage = null;
        hlsUrl = "";
        hlsMasterSelected = false;
        titleOverride = null;
        descriptionOverride = null;
        posterOverride = null;
        uploaderOverride = null;
        lengthOverride = 0;
        manifestHeaders = null;
        providerError = null;
        videoStreams.clear();
        audioStreams.clear();
        subtitles.clear();
    }

    private static String messageOf(final Throwable e) {
        Throwable current = e;
        while (current != null) {
            if (current instanceof Http.HttpException) {
                return "تعذّر تحميل الصفحة (HTTP "
                        + ((Http.HttpException) current).statusCode + ").";
            }
            if (current.getMessage() != null && !current.getMessage().trim().isEmpty()) {
                return current.getMessage().trim();
            }
            current = current.getCause();
        }
        return "تعذّر تحميل هذا العنصر من المصدر. حاول مجددًا.";
    }

    private static String string(final JsonObject object, final String key) {
        if (object == null) {
            return null;
        }
        final Object value = object.get(key);
        return value instanceof String ? (String) value : null;
    }

    private static String normalizeHttpsUrl(final String raw) {
        if (raw == null) {
            return null;
        }
        String url = raw.trim();
        if (url.isEmpty()) {
            return null;
        }
        if (url.startsWith("//")) {
            url = "https:" + url;
        }
        // PipePipe rejects cleartext HTTP on Android 9+; never forward it.
        if (!url.regionMatches(true, 0, "https://", 0, 8)) {
            return null;
        }
        return url;
    }

    private static boolean isHlsUrl(final String url) {
        return pathOf(url).toLowerCase(Locale.ROOT).contains(".m3u8");
    }

    private static boolean isMasterPlaylist(final JsonObject stream, final String url) {
        final String type = string(stream, "type");
        if (type != null && type.toLowerCase(Locale.ROOT).contains("master")) {
            return true;
        }
        final String quality = string(stream, "quality");
        if (quality != null
                && ("auto".equalsIgnoreCase(quality) || "master".equalsIgnoreCase(quality))) {
            return true;
        }
        return pathOf(url).toLowerCase(Locale.ROOT).contains("master");
    }

    private static String normalizeQuality(final String rawQuality, final String url) {
        if (rawQuality != null && !rawQuality.trim().isEmpty()) {
            return rawQuality.trim();
        }
        final Matcher matcher = URL_QUALITY_PATTERN.matcher(pathOf(url));
        return matcher.find()
                ? matcher.group(1) + "p"
                : VideoStream.RESOLUTION_UNKNOWN;
    }

    private static MediaFormat detectVideoFormat(final String declared, final String url) {
        final String type = declared == null ? "" : declared.toLowerCase(Locale.ROOT);
        if (type.contains("webm")) {
            return MediaFormat.WEBM;
        }
        if (type.contains("3gp")) {
            return MediaFormat.v3GPP;
        }
        if (type.contains("mp4") || type.contains("m4v")) {
            return MediaFormat.MPEG_4;
        }

        switch (extensionOf(url)) {
            case "webm":
                return MediaFormat.WEBM;
            case "3gp":
                return MediaFormat.v3GPP;
            case "mp4":
            case "m4v":
            default:
                // MPEG-4 is the safest fallback: it is the container used by the
                // current backend. ExoPlayer still sniffs progressive media.
                return MediaFormat.MPEG_4;
        }
    }

    private static MediaFormat detectSubtitleFormat(final String declared, final String url) {
        final String type = declared == null ? "" : declared.toLowerCase(Locale.ROOT);
        if (type.contains("vtt")) {
            return MediaFormat.VTT;
        }
        if (type.contains("srt")) {
            return MediaFormat.SRT;
        }

        final String extension = extensionOf(url);
        if ("vtt".equals(extension)) {
            return MediaFormat.VTT;
        }
        if ("srt".equals(extension)) {
            return MediaFormat.SRT;
        }
        // The current backend (subs*.strem.io) serves SubRip content from URLs without
        // a file extension. Prefer an explicit "format" field whenever it is available.
        return MediaFormat.SRT;
    }

    private static String normalizeLanguage(final String raw) {
        if (raw == null) {
            return null;
        }

        final String tag = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (tag.isEmpty()) {
            return null;
        }

        final String[] parts = tag.split("-");
        String language = parts[0];
        final String mapped = ISO3_TO_ISO1.get(language);
        if (mapped != null) {
            language = mapped;
        }

        if (!language.matches("[a-z]{2,3}")) {
            return null;
        }
        if (parts.length > 1 && parts[1].matches("[a-z]{2,4}")) {
            return language + "-" + parts[1];
        }
        return language;
    }

    private static int heightOf(final VideoStream stream) {
        if (stream.getHeight() > 0) {
            return stream.getHeight();
        }
        return parseHeight(stream.getResolution());
    }

    private static int parseHeight(final String quality) {
        if (quality == null || quality.isEmpty()) {
            return 0;
        }
        final Matcher matcher = RESOLUTION_PATTERN.matcher(quality);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    private static long parseDurationSeconds(final JsonObject object) {
        if (object == null) {
            return 0;
        }

        Object value = object.get("duration");
        if (value == null) {
            value = object.get("durationSeconds");
        }
        if (value == null) {
            value = object.get("length");
        }

        if (value instanceof Number) {
            final long seconds = ((Number) value).longValue();
            return seconds > 0 ? seconds : 0;
        }

        if (value instanceof String) {
            final String text = ((String) value).trim();
            if (text.isEmpty()) {
                return 0;
            }
            if (text.matches("\\d+")) {
                return Long.parseLong(text);
            }
            final String[] parts = text.split(":");
            if (parts.length == 2 || parts.length == 3) {
                try {
                    long total = 0;
                    for (final String part : parts) {
                        total = total * 60 + Long.parseLong(part.trim());
                    }
                    return total;
                } catch (final NumberFormatException ignored) {
                    return 0;
                }
            }
        }
        return 0;
    }

    private static String pathOf(final String url) {
        int end = url.length();
        final int query = url.indexOf('?');
        if (query >= 0) {
            end = Math.min(end, query);
        }
        final int fragment = url.indexOf('#');
        if (fragment >= 0) {
            end = Math.min(end, fragment);
        }
        return url.substring(0, end);
    }

    private static String extensionOf(final String url) {
        final String path = pathOf(url);
        final int slash = path.lastIndexOf('/');
        final int dot = path.lastIndexOf('.');
        return dot > slash ? path.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    private static Map<String, String> buildIso3ToIso1() {
        final Map<String, String> map = new HashMap<>();
        map.put("ara", "ar");
        map.put("eng", "en");
        map.put("fre", "fr");
        map.put("fra", "fr");
        map.put("spa", "es");
        map.put("ger", "de");
        map.put("deu", "de");
        map.put("ita", "it");
        map.put("por", "pt");
        map.put("pob", "pt");
        map.put("rus", "ru");
        map.put("tur", "tr");
        map.put("hin", "hi");
        map.put("urd", "ur");
        map.put("jpn", "ja");
        map.put("kor", "ko");
        map.put("chi", "zh");
        map.put("zho", "zh");
        map.put("dut", "nl");
        map.put("nld", "nl");
        map.put("pol", "pl");
        map.put("swe", "sv");
        map.put("dan", "da");
        map.put("nor", "no");
        map.put("fin", "fi");
        map.put("gre", "el");
        map.put("ell", "el");
        map.put("heb", "he");
        map.put("per", "fa");
        map.put("fas", "fa");
        map.put("may", "ms");
        map.put("msa", "ms");
        map.put("ind", "id");
        map.put("tha", "th");
        map.put("vie", "vi");
        map.put("ukr", "uk");
        map.put("rum", "ro");
        map.put("ron", "ro");
        map.put("hun", "hu");
        map.put("cze", "cs");
        map.put("ces", "cs");
        map.put("bul", "bg");
        map.put("srp", "sr");
        map.put("hrv", "hr");
        map.put("slo", "sk");
        map.put("slk", "sk");
        map.put("slv", "sl");
        map.put("lit", "lt");
        map.put("lav", "lv");
        map.put("est", "et");
        map.put("fil", "tl");
        map.put("ben", "bn");
        map.put("tam", "ta");
        map.put("tel", "te");
        map.put("mal", "ml");
        map.put("kan", "kn");
        map.put("mar", "mr");
        map.put("guj", "gu");
        map.put("pan", "pa");
        map.put("nep", "ne");
        map.put("sin", "si");
        map.put("khm", "km");
        map.put("lao", "lo");
        map.put("mya", "my");
        map.put("geo", "ka");
        map.put("kat", "ka");
        map.put("aze", "az");
        map.put("kaz", "kk");
        map.put("uzb", "uz");
        map.put("afr", "af");
        map.put("swa", "sw");
        map.put("amh", "am");
        map.put("som", "so");
        map.put("yor", "yo");
        map.put("hau", "ha");
        map.put("ibo", "ig");
        map.put("zul", "zu");
        map.put("bos", "bs");
        map.put("sqi", "sq");
        map.put("mkd", "mk");
        map.put("nob", "no");
        map.put("nno", "no");
        map.put("prs", "fa");
        map.put("kur", "ku");
        map.put("ckb", "ku");
        map.put("zht", "zh");
        map.put("zhe", "zh");
        return Collections.unmodifiableMap(map);
    }
}
