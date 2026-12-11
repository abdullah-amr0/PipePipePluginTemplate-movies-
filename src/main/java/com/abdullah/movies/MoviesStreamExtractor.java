package com.abdullah.movies;
import com.grack.nanojson.*;
import org.schabi.newpipe.extractor.*;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.linkhandler.LinkHandler;
import org.schabi.newpipe.extractor.stream.*;
import java.io.IOException;
import java.util.*;
public class MoviesStreamExtractor extends StreamExtractor {
    private JsonObject data;
    public MoviesStreamExtractor(StreamingService s, LinkHandler h) { super(s, h); }
    @Override public void onFetchPage(Downloader d) throws IOException, ExtractionException { try { data = JsonParser.object().from(d.get(getUrl()).responseBody()); } catch (Exception e) { throw new ExtractionException("Failed", e); } }
    @Override public String getName() { return data.getString("title", "Movie"); }
    @Override public StreamType getStreamType() { return StreamType.VIDEO_STREAM; }
    @Override public Description getDescription() { return new Description(data.getString("description", ""), Description.PLAIN_TEXT); }
    @Override public String getThumbnailUrl() { return data.getString("poster", ""); }
    @Override public String getHlsUrl() { JsonArray s = data.getArray("streams"); if (Objects.nonNull(s)) { for (int i = 0; i < s.size(); i++) { String u = s.getObject(i).getString("url", ""); if (u.contains(".m3u8")) return u; } } return ""; }
    @Override public List<VideoStream> getVideoStreams() { List<VideoStream> list = new ArrayList<>(); JsonArray s = data.getArray("streams"); if (Objects.nonNull(s)) { for (int i = 0; i < s.size(); i++) { JsonObject o = s.getObject(i); String u = o.getString("url", ""); if (u.contains(".m3u8") || u.length() == 0) continue; String q = o.getString("quality", "720p"); list.add(new VideoStream.Builder().setId(q + "_" + i).setContent(u, true).setIsVideoOnly(false).setMediaFormat(MediaFormat.MPEG_4).setResolution(q).build()); } } return list; }
    @Override public List<AudioStream> getAudioStreams() { return Collections.emptyList(); }
    @Override public List<VideoStream> getVideoOnlyStreams() { return Collections.emptyList(); }
    @Override public String getUploaderName() { return "TMDB"; }
    @Override public String getUploaderUrl() { return ""; }
}
