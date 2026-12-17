package com.abdullah.movies;

import com.abdullah.movies.model.EpisodeRef;
import com.abdullah.movies.model.SeriesDetails;
import com.abdullah.movies.provider.Provider;
import com.abdullah.movies.util.Cache;
import com.abdullah.movies.util.Text;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.playlist.PlaylistExtractor;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Exposes a provider series as a playlist: one {@link StreamInfoItem} per episode.
 *
 * <p>PipePipe has no dedicated series concept, so a season page inside a provider is mapped
 * to a playlist whose items open the normal stream screen.</p>
 */
public class MoviesPlaylistExtractor extends PlaylistExtractor {

    private final MoviesService service;
    private SourceUrls.Ref ref;
    private Provider provider;
    private SeriesDetails details;

    public MoviesPlaylistExtractor(final StreamingService streamingService,
                                   final ListLinkHandler linkHandler) {
        super(streamingService, linkHandler);
        this.service = streamingService instanceof MoviesService
                ? (MoviesService) streamingService : null;
    }

    @Override
    public void onFetchPage(final Downloader downloader) throws IOException, ExtractionException {
        details = null;
        provider = null;
        try {
            ref = SourceUrls.parsePlaylist(getUrl());
        } catch (final Exception e) {
            throw new ExtractionException("رابط هذا المسلسل غير صالح.", e);
        }
        if (service == null) {
            throw new ExtractionException("خدمة MoviesHub غير متاحة.");
        }
        provider = service.getProvider(ref.providerId);
        if (provider == null) {
            throw new ExtractionException(
                    "هذا المصدر غير مفعّل. فعّله من إعدادات إضافة MoviesHub.");
        }
        try {
            final Provider selected = provider;
            final String seriesKey = "series|" + provider.id() + "|" + ref.id;
            details = Cache.getOrLoad(seriesKey, 20 * 60 * 1000L,
                    () -> selected.series(downloader, ref.id, ref.title));
        } catch (final Exception e) {
            throw new ExtractionException(messageOf(e), e);
        }
    }

    @Override
    public String getName() throws ParsingException {
        if (details != null && !Text.empty(details.title)) {
            return details.title;
        }
        return Text.empty(ref == null ? null : ref.title) ? "Series" : ref.title;
    }

    @Override
    public String getThumbnailUrl() {
        if (details != null && !Text.empty(details.poster)) {
            return details.poster;
        }
        return ref == null || ref.poster == null ? "" : ref.poster;
    }

    @Override
    public String getUploaderUrl() {
        return "";
    }

    @Override
    public String getUploaderName() {
        if (details != null && !Text.empty(details.uploader)) {
            return details.uploader;
        }
        return provider == null ? "MoviesHub" : provider.displayName();
    }

    @Override
    public String getUploaderAvatarUrl() {
        return "";
    }

    @Override
    public boolean isUploaderVerified() {
        return false;
    }

    @Override
    public long getStreamCount() {
        return details == null ? ITEM_COUNT_UNKNOWN : details.episodes.size();
    }

    @Override
    public InfoItemsPage<StreamInfoItem> getInitialPage()
            throws IOException, ExtractionException {
        final List<StreamInfoItem> items = new ArrayList<>();
        if (details != null && provider != null) {
            final String poster = getThumbnailUrl();
            for (final EpisodeRef episode : details.episodes) {
                final StreamInfoItem item = new StreamInfoItem(getServiceId(),
                        SourceUrls.streamUrl(provider.id(), episode.id, ref.id, episode.title),
                        episodeName(episode), StreamType.VIDEO_STREAM);
                if (!Text.empty(episode.poster)) {
                    item.setThumbnailUrl(episode.poster);
                } else if (!poster.isEmpty()) {
                    item.setThumbnailUrl(poster);
                }
                if (episode.durationSeconds > 0) {
                    item.setDuration(episode.durationSeconds);
                }
                item.setUploaderName(getUploaderName());
                if (!Text.empty(details.description)) {
                    item.setShortDescription(details.description);
                }
                items.add(item);
            }
        }
        return new InfoItemsPage<>(items, null, Collections.emptyList());
    }

    @Override
    public InfoItemsPage<StreamInfoItem> getPage(final Page page) {
        return InfoItemsPage.emptyPage();
    }

    private static String episodeName(final EpisodeRef episode) {
        final String title = Text.clean(episode.title);
        final String marker = String.format(Locale.US, "S%02dE%02d",
                episode.season, episode.episode);
        if (title.isEmpty()) {
            return marker;
        }
        final String upper = title.toUpperCase(Locale.ROOT);
        if (upper.contains(marker) || title.contains("الحلقة")
                || upper.matches(".*\\bS\\d+\\s*E\\d+.*")) {
            return title;
        }
        return marker + " · " + title;
    }

    private static String messageOf(final Exception e) {
        Throwable current = e;
        while (current != null) {
            if (current instanceof com.abdullah.movies.util.Http.HttpException) {
                return "تعذّر تحميل الصفحة (HTTP "
                        + ((com.abdullah.movies.util.Http.HttpException) current).statusCode + ").";
            }
            if (current.getMessage() != null && !current.getMessage().trim().isEmpty()) {
                return current.getMessage().trim();
            }
            current = current.getCause();
        }
        return "تعذّر تحميل هذا المسلسل. حاول مجددًا.";
    }
}
