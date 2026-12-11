package com.abdullah.movies;
import com.grack.nanojson.*;
import org.schabi.newpipe.extractor.*;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler;
import org.schabi.newpipe.extractor.search.SearchExtractor;
import org.schabi.newpipe.extractor.stream.*;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
public class MoviesSearchExtractor extends SearchExtractor {
    private JsonArray results;
    public MoviesSearchExtractor(StreamingService s, SearchQueryHandler h) { super(s, h); }
    @Override public void onFetchPage(Downloader d) throws IOException, ExtractionException { try { String q = URLEncoder.encode(getSearchString(), StandardCharsets.UTF_8.name()); results = JsonParser.array().from(d.get(getService().getBaseUrl() + "/search?q=" + q).responseBody()); } catch (Exception e) { throw new ExtractionException("Failed", e); } }
    @Override protected ListExtractor.InfoItemsPage<InfoItem> getInitialPageInternal() { List<InfoItem> items = new ArrayList<>(); if (Objects.nonNull(results)) { for (Object o : results) { JsonObject m = (JsonObject) o; StreamInfoItem item = new StreamInfoItem(getServiceId(), getService().getBaseUrl() + "/movie/" + String.valueOf(m.get("id")), m.getString("title", "Unknown"), StreamType.VIDEO_STREAM); String p = m.getString("poster", ""); if (p.length() > 0) item.setThumbnailUrl(p); items.add(item); } } return new ListExtractor.InfoItemsPage<>(items, null, Collections.emptyList()); }
    @Override protected ListExtractor.InfoItemsPage<InfoItem> getPageInternal(Page p) { return ListExtractor.InfoItemsPage.emptyPage(); }
}
