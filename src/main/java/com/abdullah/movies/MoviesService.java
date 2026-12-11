package com.abdullah.movies;
import static java.util.Collections.singletonList;
import static org.schabi.newpipe.extractor.StreamingService.ServiceInfo.MediaCapability.VIDEO;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.channel.ChannelExtractor;
import org.schabi.newpipe.extractor.channel.ChannelTabExtractor;
import org.schabi.newpipe.extractor.comments.CommentsExtractor;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.kiosk.KioskList;
import org.schabi.newpipe.extractor.linkhandler.*;
import org.schabi.newpipe.extractor.playlist.PlaylistExtractor;
import org.schabi.newpipe.extractor.plugin.PluginPreferences;
import org.schabi.newpipe.extractor.search.SearchExtractor;
import org.schabi.newpipe.extractor.search.filter.FilterItem;
import org.schabi.newpipe.extractor.stream.StreamExtractor;
import org.schabi.newpipe.extractor.subscription.SubscriptionExtractor;
import org.schabi.newpipe.extractor.suggestion.SuggestionExtractor;
import java.util.List;
import java.util.Objects;
public class MoviesService extends StreamingService {
    private final PluginPreferences preferences;
    public MoviesService(final int id, final PluginPreferences preferences) { super(id, "MoviesHub", singletonList(VIDEO)); this.preferences = preferences; }
    @Override public String getBaseUrl() { String u = preferences.getString("base_url"); if (Objects.isNull(u) || u.trim().isEmpty()) u = "https://movie-resolve.amr735637.workers.dev"; return u.endsWith("/") ? u.substring(0, u.length() - 1) : u; }
    @Override public LinkHandlerFactory getStreamLHFactory() { return new MoviesStreamLHFactory(this); }
    @Override public SearchQueryHandlerFactory getSearchQHFactory() { return new SearchQueryHandlerFactory() { @Override public String getUrl(String q, List<FilterItem> c, List<FilterItem> s) { return getBaseUrl() + "/search?q=" + q; } }; }
    @Override public SearchExtractor getSearchExtractor(final SearchQueryHandler q) { return new MoviesSearchExtractor(this, q); }
    @Override public StreamExtractor getStreamExtractor(final LinkHandler l) { return new MoviesStreamExtractor(this, l); }
    @Override public ListLinkHandlerFactory getChannelLHFactory() { return null; }
    @Override public ListLinkHandlerFactory getChannelTabLHFactory() { return null; }
    @Override public ListLinkHandlerFactory getPlaylistLHFactory() { return null; }
    @Override public ListLinkHandlerFactory getCommentsLHFactory() { return null; }
    @Override public SuggestionExtractor getSuggestionExtractor() { return null; }
    @Override public SubscriptionExtractor getSubscriptionExtractor() { return null; }
    @Override public KioskList getKioskList() { return new KioskList(this); }
    @Override public ChannelExtractor getChannelExtractor(ListLinkHandler l) throws ExtractionException { throw new ExtractionException("Not supported"); }
    @Override public ChannelTabExtractor getChannelTabExtractor(ListLinkHandler l) throws ExtractionException { throw new ExtractionException("Not supported"); }
    @Override public PlaylistExtractor getPlaylistExtractor(ListLinkHandler l) throws ExtractionException { throw new ExtractionException("Not supported"); }
    @Override public CommentsExtractor getCommentsExtractor(ListLinkHandler l) throws ExtractionException { throw new ExtractionException("Not supported"); }
}
