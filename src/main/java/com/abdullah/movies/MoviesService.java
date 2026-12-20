package com.abdullah.movies;

import static java.util.Collections.singletonList;
import static org.schabi.newpipe.extractor.StreamingService.ServiceInfo.MediaCapability.VIDEO;

import com.abdullah.movies.provider.AflaamProvider;
import com.abdullah.movies.provider.AkwamProvider;
import com.abdullah.movies.provider.ArabSeedProvider;
import com.abdullah.movies.provider.Cima4UProvider;
import com.abdullah.movies.provider.CimaClubProvider;
import com.abdullah.movies.provider.CimaWebasProvider;
import com.abdullah.movies.provider.EgyBestProvider;
import com.abdullah.movies.provider.FiveTvProvider;
import com.abdullah.movies.provider.FushaarProvider;
import com.abdullah.movies.provider.MovizLandProvider;
import com.abdullah.movies.provider.MySeedProvider;
import com.abdullah.movies.provider.PressPlayZProvider;
import com.abdullah.movies.provider.Provider;
import com.abdullah.movies.provider.Providers;
import com.abdullah.movies.provider.TopCinemaProvider;
import com.abdullah.movies.provider.TukTukProvider;
import com.abdullah.movies.provider.WecimaProvider;

import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.channel.ChannelExtractor;
import org.schabi.newpipe.extractor.channel.ChannelTabExtractor;
import org.schabi.newpipe.extractor.comments.CommentsExtractor;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.kiosk.KioskList;
import org.schabi.newpipe.extractor.linkhandler.LinkHandler;
import org.schabi.newpipe.extractor.linkhandler.LinkHandlerFactory;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandlerFactory;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandlerFactory;
import org.schabi.newpipe.extractor.playlist.PlaylistExtractor;
import org.schabi.newpipe.extractor.plugin.PluginPreferences;
import org.schabi.newpipe.extractor.search.SearchExtractor;
import org.schabi.newpipe.extractor.search.filter.FilterItem;
import org.schabi.newpipe.extractor.stream.StreamExtractor;
import org.schabi.newpipe.extractor.subscription.SubscriptionExtractor;
import org.schabi.newpipe.extractor.suggestion.SuggestionExtractor;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

public class MoviesService extends StreamingService {

    private static final String DEFAULT_BASE_URL = "https://movie-resolve.amr735637.workers.dev";

    private final PluginPreferences preferences;
    private final List<Provider> providers;

    public MoviesService(final int id, final PluginPreferences preferences) {
        super(id, "MoviesHub", singletonList(VIDEO));
        this.preferences = preferences;
        this.providers = Collections.unmodifiableList(Providers.create(preferences,
                baseUrl(preferences), cimaClubUrl(preferences), wecimaUrl(preferences),
                mySeedUrl(preferences), settingUrl(preferences, "movizland_url",
                        MovizLandProvider.DEFAULT_BASE),
                settingUrl(preferences, "fushaar_url", FushaarProvider.DEFAULT_BASE),
                settingUrl(preferences, "cima4u_url", Cima4UProvider.DEFAULT_BASE),
                settingUrl(preferences, "topcinema_url", TopCinemaProvider.DEFAULT_BASE),
                settingUrl(preferences, "tuktuk_url", TukTukProvider.DEFAULT_BASE),
                settingUrl(preferences, "akwam_url", AkwamProvider.DEFAULT_BASE),
                settingUrl(preferences, "aflaam_url", AflaamProvider.DEFAULT_BASE),
                settingUrl(preferences, "fivetv_url", FiveTvProvider.DEFAULT_BASE),
                settingUrl(preferences, "pressplay_url", PressPlayZProvider.DEFAULT_BASE),
                settingUrl(preferences, "cimawebas_url", CimaWebasProvider.DEFAULT_BASE),
                settingUrl(preferences, "arabsed_url", ArabSeedProvider.DEFAULT_BASE),
                settingUrl(preferences, "egybest_url", EgyBestProvider.DEFAULT_BASE)));
    }

    @Override
    public String getBaseUrl() {
        return baseUrl(preferences);
    }

    public List<Provider> getProviders() {
        return providers;
    }

    public Provider getProvider(final String id) {
        return Providers.find(providers, id);
    }

    @Override
    public LinkHandlerFactory getStreamLHFactory() {
        return new MoviesStreamLHFactory(this);
    }

    @Override
    public ListLinkHandlerFactory getPlaylistLHFactory() {
        return new MoviesPlaylistLHFactory(this);
    }

    @Override
    public SearchQueryHandlerFactory getSearchQHFactory() {
        return new SearchQueryHandlerFactory() {
            @Override
            public String getUrl(final String query,
                                 final List<FilterItem> contentFilter,
                                 final List<FilterItem> sortFilter) {
                return SourceUrls.BASE + "/search?q=" + urlEncode(query);
            }
        };
    }

    @Override
    public SearchExtractor getSearchExtractor(final SearchQueryHandler queryHandler) {
        return new MoviesSearchExtractor(this, queryHandler);
    }

    @Override
    public StreamExtractor getStreamExtractor(final LinkHandler linkHandler) {
        return new MoviesStreamExtractor(this, linkHandler);
    }

    @Override
    public PlaylistExtractor getPlaylistExtractor(final ListLinkHandler linkHandler) {
        return new MoviesPlaylistExtractor(this, linkHandler);
    }

    @Override
    public ListLinkHandlerFactory getChannelLHFactory() {
        return null;
    }

    @Override
    public ListLinkHandlerFactory getChannelTabLHFactory() {
        return null;
    }

    @Override
    public ListLinkHandlerFactory getCommentsLHFactory() {
        return null;
    }

    @Override
    public SuggestionExtractor getSuggestionExtractor() {
        return null;
    }

    @Override
    public SubscriptionExtractor getSubscriptionExtractor() {
        return null;
    }

    @Override
    public KioskList getKioskList() {
        return new KioskList(this);
    }

    @Override
    public ChannelExtractor getChannelExtractor(final ListLinkHandler linkHandler)
            throws ExtractionException {
        throw new ExtractionException("Channels are not supported by MoviesHub");
    }

    @Override
    public ChannelTabExtractor getChannelTabExtractor(final ListLinkHandler linkHandler)
            throws ExtractionException {
        throw new ExtractionException("Channel tabs are not supported by MoviesHub");
    }

    @Override
    public CommentsExtractor getCommentsExtractor(final ListLinkHandler linkHandler)
            throws ExtractionException {
        throw new ExtractionException("Comments are not supported by MoviesHub");
    }

    private static String baseUrl(final PluginPreferences preferences) {
        String url = preferences.getString("base_url");
        if (url == null) {
            url = "";
        }
        url = url.trim();

        // PipePipe refuses cleartext HTTP; never let an http:// preference reach the player.
        if (!url.regionMatches(true, 0, "https://", 0, 8)) {
            url = DEFAULT_BASE_URL;
        }
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    private static String cimaClubUrl(final PluginPreferences preferences) {
        String url = preferences.getString("cimaclub_url");
        if (url == null) {
            url = "";
        }
        url = url.trim();
        if (!url.regionMatches(true, 0, "https://", 0, 8)) {
            url = CimaClubProvider.DEFAULT_BASE;
        }
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    private static String wecimaUrl(final PluginPreferences preferences) {
        String url = preferences.getString("wecima_url");
        if (url == null) {
            url = "";
        }
        url = url.trim();
        if (!url.regionMatches(true, 0, "https://", 0, 8)) {
            url = WecimaProvider.DEFAULT_BASE;
        }
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    private static String mySeedUrl(final PluginPreferences preferences) {
        String url = preferences.getString("myseed_url");
        if (url == null) {
            url = "";
        }
        url = url.trim();
        if (!url.regionMatches(true, 0, "https://", 0, 8)) {
            url = MySeedProvider.DEFAULT_BASE;
        }
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    /** Reads one of the new site URLs, falling back to the provider's known domain. */
    private static String settingUrl(final PluginPreferences preferences, final String key,
                                     final String fallback) {
        String url = preferences.getString(key);
        if (url == null) {
            url = "";
        }
        url = url.trim();
        if (!url.regionMatches(true, 0, "https://", 0, 8)) {
            url = fallback;
        }
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    private static String urlEncode(final String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value,
                    StandardCharsets.UTF_8.name());
        } catch (final Exception e) {
            return "";
        }
    }
}
