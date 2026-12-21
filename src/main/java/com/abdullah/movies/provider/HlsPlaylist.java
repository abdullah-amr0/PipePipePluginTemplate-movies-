package com.abdullah.movies.provider;

import com.abdullah.movies.util.Resolutions;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Parser for the small subset of an HLS master playlist the providers need.
 *
 * <p>NetMirror returns one master playlist per title. The video variants are video-only and
 * the audio languages are separate {@code EXT-X-MEDIA} renditions. Exposing them separately
 * lets PipePipe show its normal quality and audio-track menus instead of always playing the
 * first/default rendition of the master.</p>
 */
public final class HlsPlaylist {

    /** One {@code EXT-X-STREAM-INF} entry. */
    public static final class Variant {
        public final String uri;
        public final String resolution;
        public final int height;
        public final int bandwidth;
        public final String audioGroup;

        private Variant(final String uri, final String resolution, final int height,
                        final int bandwidth, final String audioGroup) {
            this.uri = uri;
            this.resolution = resolution;
            this.height = height;
            this.bandwidth = bandwidth;
            this.audioGroup = audioGroup;
        }
    }

    /** One {@code EXT-X-MEDIA} entry (audio or subtitle rendition). */
    public static final class Rendition {
        public final String type;
        public final String group;
        public final String name;
        public final String language;
        public final String uri;
        public final boolean isDefault;

        private Rendition(final String type, final String group, final String name,
                          final String language, final String uri, final boolean isDefault) {
            this.type = type;
            this.group = group;
            this.name = name;
            this.language = language;
            this.uri = uri;
            this.isDefault = isDefault;
        }
    }

    public final List<Variant> variants = new ArrayList<>();
    public final List<Rendition> audio = new ArrayList<>();
    public final List<Rendition> subtitles = new ArrayList<>();

    private HlsPlaylist() {
    }

    /** @return the parsed playlist, or {@code null} when the text is not an HLS master. */
    public static HlsPlaylist parse(final String masterUrl, final String text) {
        if (text == null || !text.contains("#EXTM3U")) {
            return null;
        }
        final HlsPlaylist playlist = new HlsPlaylist();
        final String[] lines = text.split("\\r?\\n");
        Map<String, String> pending = null;

        for (final String rawLine : lines) {
            final String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#EXT-X-MEDIA:")) {
                final Map<String, String> attributes =
                        attributes(line.substring("#EXT-X-MEDIA:".length()));
                final String type = value(attributes, "TYPE").toUpperCase(Locale.ROOT);
                final String uri = Urls.resolve(masterUrl, value(attributes, "URI"));
                if (uri == null) {
                    continue;
                }
                final Rendition rendition = new Rendition(type,
                        value(attributes, "GROUP-ID"),
                        value(attributes, "NAME"),
                        value(attributes, "LANGUAGE"),
                        uri,
                        "YES".equalsIgnoreCase(value(attributes, "DEFAULT")));
                if ("AUDIO".equals(type)) {
                    playlist.audio.add(rendition);
                } else if ("SUBTITLES".equals(type)) {
                    playlist.subtitles.add(rendition);
                }
                pending = null;
            } else if (line.startsWith("#EXT-X-STREAM-INF:")) {
                pending = attributes(line.substring("#EXT-X-STREAM-INF:".length()));
            } else if (!line.startsWith("#") && pending != null) {
                final String uri = Urls.resolve(masterUrl, line);
                if (uri != null) {
                    final String resolution = value(pending, "RESOLUTION");
                    final int height = height(resolution);
                    final int bandwidth = number(value(pending, "BANDWIDTH"));
                    final String fromUrl = Resolutions.fromUrl(uri);
                    final String label = height > 0 ? height + "p"
                            : fromUrl != null ? fromUrl
                            : Resolutions.fromBandwidth(bandwidth);
                    playlist.variants.add(new Variant(uri,
                            label, height, bandwidth, value(pending, "AUDIO")));
                }
                pending = null;
            }
        }
        return playlist;
    }

    /** True when the master has separate audio renditions and video-only variants. */
    public boolean hasSeparateAudio() {
        if (audio.isEmpty()) {
            return false;
        }
        for (final Variant variant : variants) {
            if (variant.audioGroup != null && !variant.audioGroup.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Builds a video-only master playlist. ExoPlayer can use it for adaptive quality, while
     * the selected language comes from the separate {@code AudioStream} PipePipe merges in.
     */
    public String videoOnlyMaster() {
        final StringBuilder out = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n");
        for (final Variant variant : variants) {
            out.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(variant.bandwidth);
            if (variant.height > 0) {
                out.append(",RESOLUTION=").append(widthFor(variant.height))
                        .append('x').append(variant.height);
            }
            out.append('\n').append(variant.uri).append('\n');
        }
        return out.toString();
    }

    /** Splits a quoted attribute list on commas that are not inside quotes. */
    private static Map<String, String> attributes(final String raw) {
        final Map<String, String> attributes = new LinkedHashMap<>();
        final StringBuilder token = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < raw.length(); i++) {
            final char c = raw.charAt(i);
            if (c == '"') {
                quoted = !quoted;
                token.append(c);
            } else if (c == ',' && !quoted) {
                putAttribute(attributes, token.toString());
                token.setLength(0);
            } else {
                token.append(c);
            }
        }
        putAttribute(attributes, token.toString());
        return attributes;
    }

    private static void putAttribute(final Map<String, String> attributes, final String raw) {
        final int equals = raw.indexOf('=');
        if (equals <= 0) {
            return;
        }
        final String key = raw.substring(0, equals).trim()
                .toUpperCase(Locale.ROOT);
        String value = raw.substring(equals + 1).trim();
        if (value.length() >= 2 && value.charAt(0) == '"'
                && value.charAt(value.length() - 1) == '"') {
            value = value.substring(1, value.length() - 1);
        }
        attributes.put(key, value);
    }

    private static String value(final Map<String, String> attributes, final String key) {
        final String value = attributes.get(key);
        return value == null ? "" : value.trim();
    }

    private static int height(final String resolution) {
        final int x = resolution == null ? -1 : resolution.toLowerCase(Locale.ROOT).indexOf('x');
        if (x < 0) {
            return 0;
        }
        return number(resolution.substring(x + 1));
    }

    private static int number(final String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (final Exception e) {
            return 0;
        }
    }

    private static int widthFor(final int height) {
        // 16:9 is accurate enough for the playlist hint; ExoPlayer uses the actual variant.
        return Math.round(height * 16f / 9f);
    }

    /** Language tag usable by {@link org.schabi.newpipe.extractor.stream.SubtitlesStream}. */
    public static String languageTag(final String raw) {
        String value = Text.empty(raw) ? "" : raw.trim();
        final int parenthesis = value.indexOf('(');
        if (parenthesis > 0) {
            value = value.substring(0, parenthesis);
        }
        final int bracket = value.indexOf('[');
        if (bracket > 0) {
            value = value.substring(0, bracket);
        }
        value = value.replace(".", "").trim();
        if (value.isEmpty()) {
            return "und";
        }
        // A few masters use underscores instead of BCP-47 dashes.
        value = value.replace('_', '-');
        return value;
    }
}
