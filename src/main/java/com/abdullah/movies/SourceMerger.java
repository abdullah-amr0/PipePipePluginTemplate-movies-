package com.abdullah.movies;

import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.provider.HlsExposure;
import com.abdullah.movies.provider.Provider;
import com.abdullah.movies.util.Resolutions;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Titles;

import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Folds several providers/editions of the same title into one playable set.
 *
 * <p>Every source/edition becomes one or more audio-track ids. Videos of that source carry
 * the matching {@code audioTrackId}, so PipePipe's native audio/dubbing menu switches the
 * source (and language) and its quality menu then lists that source's qualities. Muxed MP4
 * sources get a tiny placeholder audio entry with the same track id; selecting it keeps the
 * muxed video untouched instead of merging an external audio stream.</p>
 */
public final class SourceMerger {

    private SourceMerger() {
    }

    /** One provider/edition that loaded successfully. */
    public static final class Loaded {
        public final SourceUrls.Ref ref;
        public final Provider provider;
        public final MediaDetails details;

        public Loaded(final SourceUrls.Ref ref, final Provider provider,
                      final MediaDetails details) {
            this.ref = ref;
            this.provider = provider;
            this.details = details;
        }
    }

    public static final class Result {
        public String title = "";
        public String description = "";
        public String poster = "";
        public String uploader = "";
        public long durationSeconds;
        public final List<VideoStream> videoStreams = new ArrayList<>();
        public final List<AudioStream> audioStreams = new ArrayList<>();
        public final List<SubtitlesStream> subtitles = new ArrayList<>();
    }

    public static Result merge(final List<Loaded> loaded) {
        final Result result = new Result();
        if (loaded == null) {
            return result;
        }
        final Set<String> uploaders = new LinkedHashSet<>();
        final Set<String> usedTrackIds = new HashSet<>();
        final Set<String> seenVideos = new HashSet<>();
        final Set<String> seenSubtitles = new HashSet<>();

        int si = 0;
        for (final Loaded part : loaded) {
            if (part == null || part.provider == null || part.details == null) {
                continue;
            }
            final MediaDetails details = part.details;
            final String providerName = Text.empty(part.provider.displayName())
                    ? part.provider.id() : part.provider.displayName().trim();
            uploaders.add(providerName);
            final String edition = part.ref == null || part.ref.edition == null
                    ? "" : part.ref.edition.trim();
            final String sourceLabel = providerName + (edition.isEmpty() ? "" : " · " + edition);

            if (result.title.isEmpty()) {
                final String raw = !Text.empty(details.title) ? details.title
                        : (part.ref == null ? "" : part.ref.title);
                final String clean = Titles.displayTitle(raw);
                result.title = clean.isEmpty() ? Text.clean(raw) : clean;
            }
            if (result.description.isEmpty() && !Text.empty(details.description)) {
                result.description = details.description.trim();
            }
            if (result.poster.isEmpty() && !Text.empty(details.poster)) {
                result.poster = details.poster.trim();
            }
            if (details.durationSeconds > result.durationSeconds) {
                result.durationSeconds = details.durationSeconds;
            }

            final String codecLabel = providerName
                    + (edition.isEmpty() ? "" : " " + edition);
            final Map<String, String> trackIds = new LinkedHashMap<>();
            final Map<String, String> trackNames = new LinkedHashMap<>();
            final Map<String, String> trackLocales = new LinkedHashMap<>();
            final Map<String, List<AudioStream>> groups = new LinkedHashMap<>();
            final Map<String, AudioStream> representatives = new LinkedHashMap<>();

            for (final AudioStream audio : details.audioStreams) {
                if (audio == null || Text.empty(audio.getContent())) {
                    continue;
                }
                String orig = audio.getAudioTrackId();
                if (orig == null || orig.trim().isEmpty()) {
                    orig = "__default";
                }
                groups.computeIfAbsent(orig, k -> new ArrayList<>()).add(audio);
                final AudioStream present = representatives.get(orig);
                if (present == null || audioQuality(audio) > audioQuality(present)) {
                    representatives.put(orig, audio);
                }
            }

            int audioIndex = 0;
            for (final Map.Entry<String, List<AudioStream>> entry : groups.entrySet()) {
                final String orig = entry.getKey();
                final String baseId = "s" + si + "_" + sanitize(orig);
                final String trackId = uniqueTrackId(baseId, usedTrackIds);
                final AudioStream rep = representatives.get(orig);
                final String locale = rep == null || rep.getAudioLocale() == null
                        ? "" : rep.getAudioLocale().trim();
                String lang = rep == null || Text.empty(rep.getAudioTrackName())
                        ? displayLanguage(locale) : rep.getAudioTrackName().trim();
                final String fullName = lang.isEmpty() ? sourceLabel
                        : sourceLabel + " · " + lang;
                trackIds.put(orig, trackId);
                trackNames.put(trackId, fullName);
                trackLocales.put(trackId, locale.isEmpty() ? "ar" : locale);
                for (final AudioStream audio : entry.getValue()) {
                    try {
                        final AudioStream.Builder builder = new AudioStream.Builder()
                                .setId("s" + si + "_a" + audioIndex++)
                                .setContent(audio.getContent(), audio.isUrl())
                                .setMediaFormat(audio.getFormat() == null
                                        ? MediaFormat.M4A : audio.getFormat())
                                .setDeliveryMethod(audio.getDeliveryMethod())
                                .setAudioTrackId(trackId)
                                .setAudioTrackName(fullName)
                                .setAudioLocale(locale.isEmpty() ? "ar" : locale)
                                .setAverageBitrate(audio.getAverageBitrate() > 0
                                        ? audio.getAverageBitrate() : 128000);
                        if (!Text.empty(audio.getCodec())) {
                            builder.setCodec(audio.getCodec());
                        }
                        if (!Text.empty(audio.getQuality())) {
                            builder.setQuality(audio.getQuality());
                        }
                        builder.setIsDrc(audio.isDrc());
                        if (!Text.empty(audio.getManifestUrl())) {
                            builder.setManifestUrl(audio.getManifestUrl());
                        }
                        final Map<String, String> headers = audio.getRequestHeaders();
                        if (headers != null && !headers.isEmpty()) {
                            builder.setRequestHeaders(headers);
                        } else if (details.manifestHeaders != null
                                && !details.manifestHeaders.isEmpty()) {
                            builder.setRequestHeaders(details.manifestHeaders);
                        }
                        result.audioStreams.add(builder.build());
                    } catch (final Exception ignored) {
                        // skip one malformed rendition, keep the rest playable
                    }
                }
            }

            if (groups.isEmpty()) {
                // Muxed source: expose one selectable source/edition track. Its placeholder
                // audio is never merged because the selected video carries the same track id.
                final String trackId = uniqueTrackId("s" + si + "_mux", usedTrackIds);
                trackNames.put(trackId, sourceLabel);
                trackLocales.put(trackId, "ar");
                final String content = firstContent(details);
                if (!Text.empty(content)) {
                    try {
                        final boolean hls = HlsExposure.looksLikeHls(content);
                        final AudioStream.Builder builder = new AudioStream.Builder()
                                .setId("s" + si + "_a" + audioIndex)
                                .setContent(content, true)
                                .setMediaFormat(MediaFormat.M4A)
                                .setDeliveryMethod(hls ? DeliveryMethod.HLS
                                        : DeliveryMethod.PROGRESSIVE_HTTP)
                                .setAudioTrackId(trackId)
                                .setAudioTrackName(sourceLabel)
                                .setAudioLocale("ar")
                                .setAverageBitrate(96000)
                                .setCodec("aac");
                        if (hls && hlsManifestHeaders(details) != null) {
                            builder.setRequestHeaders(hlsManifestHeaders(details));
                        }
                        result.audioStreams.add(builder.build());
                    } catch (final Exception ignored) {
                        // video streams still play
                    }
                }
                trackIds.put("__mux", trackId);
                trackIds.put("__default", trackId);
            }

            String defaultTrackId = defaultTrackId(trackIds, trackNames, trackLocales);
            if (defaultTrackId == null && !trackIds.isEmpty()) {
                defaultTrackId = trackIds.values().iterator().next();
            }

            int videoIndex = 0;
            for (final VideoStream video : details.videoStreams) {
                if (video == null || Text.empty(video.getContent())) {
                    continue;
                }
                String orig = video.getAudioTrackId();
                if (orig == null || !trackIds.containsKey(orig)) {
                    orig = null;
                }
                final String primaryTrackId = orig != null
                        ? trackIds.get(orig) : defaultTrackId;
                if (primaryTrackId == null) {
                    continue;
                }

                // HLS masters with several audio renditions expose one set of shared
                // video-only variants. PipePipe filters videos by the selected audio
                // track, so bind an identical copy of those variants to every audio
                // track of this provider; the quality menu then stays populated and
                // shows this source's qualities for every dub/language of the source.
                final List<String> targetTracks = new ArrayList<>();
                if (video.isVideoOnly() && groups.size() > 1) {
                    for (final String providerTrackId : trackIds.values()) {
                        if (!targetTracks.contains(providerTrackId)) {
                            targetTracks.add(providerTrackId);
                        }
                    }
                } else {
                    targetTracks.add(primaryTrackId);
                }

                for (final String trackId : targetTracks) {
                    if (!seenVideos.add(trackId + "|" + video.getContent())) {
                        continue;
                    }
                    final VideoStream merged = cloneVideo(video,
                            "s" + si + "_v" + videoIndex++, codecLabel, trackId,
                            trackNames.get(trackId), trackLocales.get(trackId), details);
                    if (merged == null) {
                        continue;
                    }
                    result.videoStreams.add(merged);
                    // A track-less twin is ignored by the player's source filter (it
                    // requires an exact track id) but makes PipePipe's download dialog
                    // list self-contained (muxed) streams from every source too, labeled
                    // by provider. Video-only HLS variants deliberately get no twin:
                    // the download dialog pairs every video-only entry with the same
                    // default audio stream, so exposing another source's video variant
                    // there would download it with the wrong audio.
                    if (!video.isVideoOnly()) {
                        final VideoStream downloadable = cloneVideo(video,
                                "s" + si + "_d" + videoIndex++, codecLabel, null,
                                null, null, details);
                        if (downloadable != null) {
                            result.videoStreams.add(downloadable);
                        }
                    }
                }
            }

            // Fallback master that could not be split by HlsExposure.
            if (!Text.empty(details.hlsUrl)) {
                final String hlsTrack = defaultTrackId;
                if (hlsTrack != null && seenVideos.add(hlsTrack + "|" + details.hlsUrl)) {
                    try {
                        final VideoStream.Builder builder = new VideoStream.Builder()
                                .setId("s" + si + "_v" + videoIndex)
                                .setContent(details.hlsUrl, true)
                                .setIsVideoOnly(false)
                                .setResolution(Resolutions.safe(null, 0, details.hlsUrl))
                                .setMediaFormat(MediaFormat.MPEG_4)
                                .setDeliveryMethod(DeliveryMethod.HLS)
                                .setCodec(codecLabel)
                                .setAudioTrackId(hlsTrack)
                                .setAudioTrackName(trackNames.get(hlsTrack))
                                .setAudioLocale(trackLocales.get(hlsTrack));
                        if (details.manifestHeaders != null
                                && !details.manifestHeaders.isEmpty()) {
                            builder.setRequestHeaders(details.manifestHeaders);
                        }
                        result.videoStreams.add(builder.build());
                    } catch (final Exception ignored) {
                        // explicit streams still play
                    }
                }
            }

            int subIndex = 0;
            for (final SubtitlesStream subtitle : details.subtitles) {
                if (subtitle == null || Text.empty(subtitle.getContent())) {
                    continue;
                }
                if (!seenSubtitles.add(subtitle.getContent())) {
                    continue;
                }
                try {
                    final String tag = subtitle.getLanguageTag();
                    final SubtitlesStream.Builder builder = new SubtitlesStream.Builder()
                            .setId("s" + si + "_sub" + subIndex++)
                            .setContent(subtitle.getContent(), subtitle.isUrl())
                            .setMediaFormat(subtitle.getFormat() == null
                                    ? MediaFormat.VTT : subtitle.getFormat())
                            .setLanguageCode(Text.empty(tag) ? "und" : tag)
                            .setAutoGenerated(subtitle.isAutoGenerated());
                    final Map<String, String> headers = subtitle.getRequestHeaders();
                    if (headers != null && !headers.isEmpty()) {
                        builder.setRequestHeaders(headers);
                    } else if (details.manifestHeaders != null
                            && !details.manifestHeaders.isEmpty()) {
                        builder.setRequestHeaders(details.manifestHeaders);
                    }
                    result.subtitles.add(builder.build());
                } catch (final Exception ignored) {
                    // skip an unusual language tag
                }
            }

            si++;
        }

        // PipePipe's download dialog pairs a video-only download with the first audio
        // stream matching the preferred language in list order, while its default track
        // choice walks the list sorted by track name. Keeping audio streams sorted by
        // track name makes that pairing pick the same provider/language as the default
        // track (the player menu sorts them the same way anyway).
        Collections.sort(result.audioStreams, new Comparator<AudioStream>() {
            @Override
            public int compare(final AudioStream a, final AudioStream b) {
                final String na = a == null || a.getAudioTrackName() == null
                        ? "" : a.getAudioTrackName();
                final String nb = b == null || b.getAudioTrackName() == null
                        ? "" : b.getAudioTrackName();
                return na.compareToIgnoreCase(nb);
            }
        });

        if (result.uploader.isEmpty() && !uploaders.isEmpty()) {
            final StringBuilder sb = new StringBuilder();
            for (final String name : uploaders) {
                if (sb.length() > 0) {
                    sb.append(" · ");
                }
                sb.append(name);
            }
            result.uploader = sb.toString();
        }
        return result;
    }

    private static String firstContent(final MediaDetails details) {
        for (final VideoStream video : details.videoStreams) {
            if (video != null && !Text.empty(video.getContent())) {
                return video.getContent();
            }
        }
        return details.hlsUrl;
    }

    private static Map<String, String> hlsManifestHeaders(final MediaDetails details) {
        return details.manifestHeaders == null || details.manifestHeaders.isEmpty()
                ? null : details.manifestHeaders;
    }

    private static String defaultTrackId(final Map<String, String> trackIds,
                                         final Map<String, String> names,
                                         final Map<String, String> locales) {
        String first = null;
        for (final String trackId : trackIds.values()) {
            if (first == null) {
                first = trackId;
            }
            final String name = names.get(trackId);
            final String locale = locales.get(trackId);
            if (name != null && (name.contains("(Default)") || name.contains("(Original)"))) {
                return trackId;
            }
            if (locale != null && (locale.equalsIgnoreCase("ar")
                    || locale.toLowerCase(Locale.ROOT).startsWith("ara"))) {
                return trackId;
            }
        }
        return first;
    }

    private static VideoStream cloneVideo(final VideoStream video, final String id,
                                          final String codecLabel, final String trackId,
                                          final String trackName, final String locale,
                                          final MediaDetails details) {
        try {
            final VideoStream.Builder builder = new VideoStream.Builder()
                    .setId(id)
                    .setContent(video.getContent(), video.isUrl())
                    .setMediaFormat(video.getFormat() == null
                            ? MediaFormat.MPEG_4 : video.getFormat())
                    .setDeliveryMethod(video.getDeliveryMethod())
                    .setIsVideoOnly(video.isVideoOnly())
                    .setResolution(Resolutions.safe(video.getResolution(),
                            video.getHeight(), video.getContent()))
                    .setCodec(codecLabel);
            if (trackId != null) {
                builder.setAudioTrackId(trackId);
            }
            if (trackName != null) {
                builder.setAudioTrackName(trackName);
            }
            if (locale != null) {
                builder.setAudioLocale(locale);
            }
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
            final Map<String, String> headers = video.getRequestHeaders();
            if (headers != null && !headers.isEmpty()) {
                builder.setRequestHeaders(headers);
            } else if (details.manifestHeaders != null
                    && !details.manifestHeaders.isEmpty()) {
                builder.setRequestHeaders(details.manifestHeaders);
            }
            return builder.build();
        } catch (final Exception e) {
            return null;
        }
    }

    private static int audioQuality(final AudioStream stream) {
        return stream.getAverageBitrate() > 0 ? stream.getAverageBitrate()
                : stream.getBitrate() > 0 ? stream.getBitrate() : 128000;
    }

    private static String uniqueTrackId(final String base, final Set<String> used) {
        String candidate = base;
        int suffix = 2;
        while (!used.add(candidate)) {
            candidate = base + "_" + suffix++;
        }
        return candidate;
    }

    private static String sanitize(final String raw) {
        final String value = raw == null ? "" : raw.replaceAll("[^A-Za-z0-9]+", "_");
        return value.isEmpty() ? "a" : value;
    }

    /** Human language name for the audio menu, Arabic names where available. */
    private static String displayLanguage(final String tag) {
        if (Text.empty(tag)) {
            return "";
        }
        final String lower = tag.trim().toLowerCase(Locale.ROOT);
        if (lower.equals("ar") || lower.equals("ara") || lower.startsWith("ar-")) {
            return "العربية";
        }
        if (lower.equals("en") || lower.equals("eng") || lower.startsWith("en-")) {
            return "English";
        }
        if (lower.equals("fr") || lower.equals("fre") || lower.equals("fra")) {
            return "Français";
        }
        if (lower.equals("es") || lower.equals("spa")) {
            return "Español";
        }
        if (lower.equals("tr") || lower.equals("tur")) {
            return "Türkçe";
        }
        if (lower.equals("hi") || lower.equals("hin")) {
            return "हिन्दी";
        }
        if (lower.equals("ja") || lower.equals("jpn")) {
            return "日本語";
        }
        if (lower.equals("ko") || lower.equals("kor")) {
            return "한국어";
        }
        if (lower.equals("zh") || lower.equals("chi") || lower.equals("zho")) {
            return "中文";
        }
        if (lower.equals("und") || lower.isEmpty()) {
            return "";
        }
        try {
            final String name = Locale.forLanguageTag(lower)
                    .getDisplayLanguage(new Locale("ar"));
            if (name != null && !name.isEmpty() && !name.equalsIgnoreCase(lower)) {
                return name;
            }
        } catch (final Exception ignored) {
            // fall through
        }
        return tag;
    }
}
