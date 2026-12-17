package com.abdullah.movies.provider;

import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;

import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Exposes every quality, separated audio track and subtitle rendition of an HLS master.
 *
 * <p>Many of the Arabic hosts serve a single master playlist whose video variants are
 * video-only and whose audio languages are separate {@code EXT-X-MEDIA} entries. If the
 * provider only hands PipePipe the master URL, the player silently uses the first/default
 * audio rendition, so only one dubbing appears. Splitting the master into normal
 * {@link VideoStream}, {@link AudioStream} and {@link SubtitlesStream} entries gives PipePipe
 * its native quality menu and audio-language menu instead.</p>
 */
public final class HlsExposure {

    private HlsExposure() {
    }

    /** True for URLs that are likely to be an HLS playlist (including {@code master.txt}). */
    public static boolean looksLikeHls(final String url) {
        if (url == null) {
            return false;
        }
        final String path = Urls.pathOf(url).toLowerCase(Locale.ROOT);
        return path.contains(".m3u8") || path.contains("/hls/") || path.endsWith("master.txt")
                || path.contains("/hls2/") || path.contains("/hls3/") || path.contains("/hls4/");
    }

    /**
     * Fetches and parses the master playlist, then adds every selectable stream to
     * {@code details}. Returns {@code true} when the manifest was parsed and at least one
     * stream was exposed. On failure nothing is changed, so the caller can keep the plain
     * {@code hlsUrl} as a fallback.
     */
    public static boolean expose(final Downloader downloader, final String masterUrl,
                                 final Map<String, String> requestHeaders,
                                 final String server, final MediaDetails details) {
        if (downloader == null || Text.empty(masterUrl) || details == null) {
            return false;
        }
        final Map<String, String> headers = requestHeaders != null && !requestHeaders.isEmpty()
                ? new LinkedHashMap<>(requestHeaders)
                : details.manifestHeaders == null ? new LinkedHashMap<String, String>()
                : new LinkedHashMap<>(details.manifestHeaders);
        try {
            final Response response = Http.get(downloader, masterUrl, headers);
            final String body = response.responseBody();
            final String finalUrl = Http.finalUrl(response, masterUrl);
            final HlsPlaylist playlist = HlsPlaylist.parse(finalUrl, body);
            if (playlist == null || playlist.variants.isEmpty()) {
                return false;
            }
            final boolean separateAudio = playlist.hasSeparateAudio();
            final String serverTag = tagOf(server);
            String defaultTrackId = null;
            if (separateAudio) {
                defaultTrackId = addAudioRenditions(playlist, headers, server, serverTag, details);
                if (defaultTrackId == null) {
                    // Separate audio was declared but no playable rendition was exposed.
                    // Keep the manifest as a normal muxed stream instead of video-only.
                    addVariants(playlist, headers, serverTag, false, null, details);
                    addSubtitleRenditions(playlist, headers, details);
                    return true;
                }
            }

            addVariants(playlist, headers, serverTag, separateAudio, defaultTrackId, details);

            if (separateAudio) {
                try {
                    final VideoStream.Builder builder = new VideoStream.Builder()
                            .setId("hls_" + serverTag + "auto")
                            .setContent(playlist.videoOnlyMaster(), false)
                            .setManifestUrl(finalUrl)
                            .setIsVideoOnly(true)
                            .setResolution("Auto")
                            .setMediaFormat(MediaFormat.MPEG_4)
                            .setDeliveryMethod(DeliveryMethod.HLS);
                    if (!headers.isEmpty()) {
                        builder.setRequestHeaders(headers);
                    }
                    if (defaultTrackId != null) {
                        builder.setAudioTrackId(defaultTrackId);
                    }
                    details.videoStreams.add(builder.build());
                } catch (final Exception ignored) {
                    // explicit variants still play
                }
            }
            addSubtitleRenditions(playlist, headers, details);
            return true;
        } catch (final Exception ignored) {
            return false;
        }
    }

    private static void addVariants(final HlsPlaylist playlist,
                                    final Map<String, String> headers, final String serverTag,
                                    final boolean videoOnly, final String defaultTrackId,
                                    final MediaDetails details) {
        for (int i = 0; i < playlist.variants.size(); i++) {
            final HlsPlaylist.Variant variant = playlist.variants.get(i);
            try {
                final VideoStream.Builder builder = new VideoStream.Builder()
                        .setId("hls_" + serverTag + i + "_" + variant.resolution)
                        .setContent(variant.uri, true)
                        .setIsVideoOnly(videoOnly)
                        .setResolution(variant.resolution)
                        .setMediaFormat(MediaFormat.MPEG_4)
                        .setDeliveryMethod(DeliveryMethod.HLS);
                if (!headers.isEmpty()) {
                    builder.setRequestHeaders(headers);
                }
                if (defaultTrackId != null) {
                    builder.setAudioTrackId(defaultTrackId);
                }
                details.videoStreams.add(builder.build());
            } catch (final Exception ignored) {
                // one malformed variant must not hide the others
            }
        }
    }

    /**
     * Adds every audio rendition and returns the track id of the preferred (Arabic first)
     * rendition so the matching video variants can be bound to it.
     */
    private static String addAudioRenditions(final HlsPlaylist playlist,
                                             final Map<String, String> headers,
                                             final String server, final String serverTag,
                                             final MediaDetails details) {
        if (playlist.audio.isEmpty()) {
            return null;
        }
        int arabic = -1;
        int manifestDefault = -1;
        int english = -1;
        for (int i = 0; i < playlist.audio.size(); i++) {
            final HlsPlaylist.Rendition rendition = playlist.audio.get(i);
            final String locale = localeOf(rendition.language, rendition.name);
            final String name = rendition.name == null ? ""
                    : rendition.name.toLowerCase(Locale.ROOT);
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
        String preferredTrackId = null;
        for (int i = 0; i < playlist.audio.size(); i++) {
            final HlsPlaylist.Rendition rendition = playlist.audio.get(i);
            final String locale = localeOf(rendition.language, rendition.name);
            final Integer sameLocale = seen.get(locale);
            final int occurrence = sameLocale == null ? 1 : sameLocale + 1;
            seen.put(locale, occurrence);
            String trackId = locale;
            if (occurrence > 1) {
                trackId = locale + "." + occurrence;
            }
            if (!serverTag.isEmpty()) {
                trackId = serverTag + "_" + trackId;
            }
            String name = rendition.name == null || rendition.name.trim().isEmpty()
                    ? displayName(locale) : rendition.name.trim();
            if (i == preferred) {
                name = name + (arabic >= 0 ? " (Default)" : " (Original)");
                preferredTrackId = trackId;
            }
            if (server != null && !server.trim().isEmpty()
                    && !name.toLowerCase(Locale.ROOT).contains(server.toLowerCase(Locale.ROOT))) {
                name = name + " · " + server.trim();
            }
            try {
                final AudioStream.Builder builder = new AudioStream.Builder()
                        .setId("audio_" + serverTag + i + "_" + locale)
                        .setContent(rendition.uri, true)
                        .setMediaFormat(MediaFormat.M4A)
                        .setCodec("aac")
                        .setAverageBitrate(128000)
                        .setDeliveryMethod(DeliveryMethod.HLS)
                        .setAudioTrackId(trackId)
                        .setAudioTrackName(name)
                        .setAudioLocale(locale);
                if (!headers.isEmpty()) {
                    builder.setRequestHeaders(headers);
                }
                details.audioStreams.add(builder.build());
            } catch (final Exception ignored) {
                // keep the other languages available
            }
        }
        return preferredTrackId;
    }

    private static void addSubtitleRenditions(final HlsPlaylist playlist,
                                              final Map<String, String> headers,
                                              final MediaDetails details) {
        // Keep one entry per language tag, preferring the plain track over "[CC]" variants.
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
                if (!headers.isEmpty()) {
                    builder.setRequestHeaders(headers);
                }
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
        // A subtitle rendition is often a one-file HLS playlist whose only segment is the
        // VTT file with the same URL and a different suffix.
        String url = playlistUrl;
        if (url.toLowerCase(Locale.ROOT).contains(".m3u8")) {
            url = url.replaceAll("(?i)\\.m3u8(?=$|[?#])", ".vtt");
        }
        return url.replace(" ", "%20")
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
            final String name = Locale.forLanguageTag(locale).getDisplayLanguage(Locale.ENGLISH);
            if (!name.isEmpty()) {
                return name;
            }
        } catch (final Exception ignored) {
            // fall through
        }
        return locale;
    }

    private static String localeOf(final String language, final String name) {
        String tag = HlsPlaylist.languageTag(language);
        if (tag.isEmpty() || "und".equalsIgnoreCase(tag)) {
            final String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
            if (lower.contains("arab") || lower.contains("عرب")) {
                return "ar";
            }
            return "und";
        }
        final String lower = tag.toLowerCase(Locale.ROOT);
        if (lower.startsWith("ara")) {
            return "ar";
        }
        if (lower.startsWith("eng")) {
            return "en";
        }
        if (lower.startsWith("fre") || lower.startsWith("fra")) {
            return "fr";
        }
        if (lower.startsWith("spa")) {
            return "es";
        }
        if (lower.startsWith("ger") || lower.startsWith("deu")) {
            return "de";
        }
        if (lower.startsWith("ita")) {
            return "it";
        }
        if (lower.startsWith("por")) {
            return "pt";
        }
        if (lower.startsWith("rus")) {
            return "ru";
        }
        if (lower.startsWith("tur")) {
            return "tr";
        }
        if (lower.startsWith("hin")) {
            return "hi";
        }
        if (lower.startsWith("jpn")) {
            return "ja";
        }
        if (lower.startsWith("kor")) {
            return "ko";
        }
        if (lower.startsWith("chi") || lower.startsWith("zho")) {
            return "zh";
        }
        return tag;
    }

    private static String tagOf(final String server) {
        if (server == null) {
            return "";
        }
        final String tag = server.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "");
        return tag.isEmpty() ? "" : tag + "_";
    }
}
