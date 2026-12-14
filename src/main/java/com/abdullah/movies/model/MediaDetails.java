package com.abdullah.movies.model;

import com.abdullah.movies.util.Text;

import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Everything needed to play a single item. */
public final class MediaDetails {

    public String title;
    public String description;
    public String poster;
    public String uploader;
    public long durationSeconds;

    public String hlsUrl = "";
    public Map<String, String> manifestHeaders;

    public final List<VideoStream> videoStreams = new ArrayList<>();
    public final List<AudioStream> audioStreams = new ArrayList<>();
    public final List<SubtitlesStream> subtitles = new ArrayList<>();

    public Map<String, String> headers(final String referer) {
        final Map<String, String> headers = new LinkedHashMap<>();
        if (manifestHeaders != null) {
            headers.putAll(manifestHeaders);
        }
        if (referer != null && !referer.isEmpty()) {
            headers.put("Referer", referer);
        }
        return headers;
    }

    /**
     * Builds a progressive, muxed video stream. Per stream headers are essential for the file
     * hosts, which reject requests without their own Referer.
     */
    public static VideoStream video(final String id, final String url, final String quality,
                                    final Map<String, String> requestHeaders,
                                    final String server) {
        final String resolution = Text.empty(quality) || "auto".equalsIgnoreCase(quality)
                ? "Auto" : quality;
        final String suffix = server == null || server.isEmpty()
                ? "" : "-" + server.toLowerCase(java.util.Locale.ROOT);
        final VideoStream.Builder builder = new VideoStream.Builder()
                .setId(id + suffix)
                .setContent(url, true)
                .setIsVideoOnly(false)
                .setResolution(resolution)
                .setMediaFormat(MediaFormat.MPEG_4);
        if (requestHeaders != null && !requestHeaders.isEmpty()) {
            builder.setRequestHeaders(requestHeaders);
        }
        try {
            return builder.build();
        } catch (final Exception e) {
            return null;
        }
    }
}
