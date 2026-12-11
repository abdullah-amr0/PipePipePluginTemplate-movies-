package com.abdullah.movies;

import com.grack.nanojson.*;
import org.schabi.newpipe.extractor.*;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.linkhandler.LinkHandler;
import org.schabi.newpipe.extractor.stream.*;
import java.io.IOException;
import java.util.*;
import java.util.regex.*;

public class MoviesStreamExtractor extends StreamExtractor {
    private JsonObject data;
    private final List<String> resolvedHls = new ArrayList<>();
    private final List<VideoStream> resolvedVideos = new ArrayList<>();

    public MoviesStreamExtractor(StreamingService s, LinkHandler h) {
        super(s, h);
    }

    @Override
    public void onFetchPage(Downloader d) throws IOException, ExtractionException {
        try {
            data = JsonParser.object().from(d.get(getUrl()).responseBody());
        } catch (Exception e) {
            throw new ExtractionException("Failed to fetch movie metadata", e);
        }

        String tmdbId = data.getString("id", "");
        // 1. جمع الروابط القادمة من الـ Worker (مثل archive.org)
        JsonArray s = data.getArray("streams");
        if (Objects.nonNull(s)) {
            for (int i = 0; i < s.size(); i++) {
                JsonObject o = s.getObject(i);
                String u = o.getString("url", "");
                if (u.isEmpty()) continue;
                if (u.contains(".m3u8")) {
                    resolvedHls.add(u);
                } else {
                    String q = o.getString("quality", "720p");
                    MediaFormat fmt = MediaFormat.MPEG_4;
                    resolvedVideos.add(new VideoStream.Builder()
                        .setId(q + "_" + i)
                        .setContent(u, true)
                        .setIsVideoOnly(false)
                        .setMediaFormat(fmt)
                        .setResolution(q)
                        .build());
                }
            }
        }

        // 2. استخراج مباشر من هاتفك (Residential IP) لتجاوز حظر الخوادم السحابية
        if (!tmdbId.isEmpty() && resolvedHls.isEmpty() && resolvedVideos.isEmpty()) {
            String[] sources = new String[] {
                "https://vidsrc.su/embed/movie/" + tmdbId,
                "https://moviesapi.club/movie/" + tmdbId,
                "https://player.videasy.net/movie/" + tmdbId
            };
            Pattern mediaPattern = Pattern.compile("(https?://[^\"'\\\\\\s]+\\.(?:m3u8|mp4)(?:\\?[^\"'\\\\\\s]*)?)");
            for (String src : sources) {
                try {
                    String body = d.get(src).responseBody();
                    Matcher m = mediaPattern.matcher(body);
                    int idx = 0;
                    while (m.find()) {
                        String foundUrl = m.group(1);
                        if (foundUrl.contains(".m3u8")) {
                            resolvedHls.add(foundUrl);
                            break;
                        } else if (foundUrl.contains(".mp4")) {
                            resolvedVideos.add(new VideoStream.Builder()
                                .setId("direct_" + idx++)
                                .setContent(foundUrl, true)
                                .setIsVideoOnly(false)
                                .setMediaFormat(MediaFormat.MPEG_4)
                                .setResolution("720p")
                                .build());
                        }
                    }
                    if (!resolvedHls.isEmpty() || !resolvedVideos.isEmpty()) break;
                } catch (Exception ignored) {}
            }
        }
    }

    @Override public String getName() { return data.getString("title", "Movie"); }
    @Override public StreamType getStreamType() { return StreamType.VIDEO_STREAM; }
    @Override public Description getDescription() { return new Description(data.getString("description", ""), Description.PLAIN_TEXT); }
    @Override public String getThumbnailUrl() { return data.getString("poster", ""); }
    @Override public String getHlsUrl() { return resolvedHls.isEmpty() ? "" : resolvedHls.get(0); }
    @Override public List<VideoStream> getVideoStreams() { return resolvedVideos; }
    @Override public List<AudioStream> getAudioStreams() { return Collections.emptyList(); }
    @Override public List<VideoStream> getVideoOnlyStreams() { return Collections.emptyList(); }
    @Override public String getUploaderName() { return "MoviesHub"; }
    @Override public String getUploaderUrl() { return ""; }
}
