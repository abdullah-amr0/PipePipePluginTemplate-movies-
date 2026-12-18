package com.abdullah.movies;

import com.abdullah.movies.model.EpisodeRef;
import com.abdullah.movies.model.SeriesDetails;
import com.abdullah.movies.provider.Provider;
import com.abdullah.movies.util.Cache;
import com.abdullah.movies.util.Parallel;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Titles;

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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Exposes one unified series playlist. Every provider's series ref is loaded in parallel
 * and the episodes are merged by season/episode; each episode item carries the refs of all
 * providers so playback exposes their qualities, languages and subtitles together.
 */
public class MoviesPlaylistExtractor extends PlaylistExtractor {

    private final MoviesService service;
    private List<SourceUrls.Ref> refs = new ArrayList<>();
    private final List<SourceUrls.Ref> loadedRefs = new ArrayList<>();
    private final List<SeriesDetails> loadedDetails = new ArrayList<>();
    private final List<MergedEpisode> episodes = new ArrayList<>();
    private String mergedTitle = "";
    private String mergedPoster = "";
    private String mergedDescription = "";
    private String mergedUploader = "";

    public MoviesPlaylistExtractor(final StreamingService streamingService,
                                   final ListLinkHandler linkHandler) {
        super(streamingService, linkHandler);
        this.service = streamingService instanceof MoviesService
                ? (MoviesService) streamingService : null;
    }

    @Override
    public void onFetchPage(final Downloader downloader) throws IOException, ExtractionException {
        loadedRefs.clear();
        loadedDetails.clear();
        episodes.clear();
        mergedTitle = "";
        mergedPoster = "";
        mergedDescription = "";
        mergedUploader = "";
        try {
            refs = SourceUrls.parsePlaylist(getUrl());
        } catch (final Exception e) {
            throw new ExtractionException("رابط هذا المسلسل غير صالح.", e);
        }
        if (service == null) {
            throw new ExtractionException("خدمة MoviesHub غير متاحة.");
        }

        final List<Future<SeriesDetails>> futures = new ArrayList<>();
        final List<SourceUrls.Ref> futureRefs = new ArrayList<>();
        final List<Provider> futureProviders = new ArrayList<>();
        for (final SourceUrls.Ref ref : refs) {
            final Provider provider = service.getProvider(ref.providerId);
            if (provider == null) {
                continue;
            }
            futureRefs.add(ref);
            futureProviders.add(provider);
            futures.add(Parallel.submit(() -> {
                final String cacheKey = "series|" + provider.id() + "|" + ref.id + "|"
                        + (ref.title == null ? "" : ref.title);
                return Cache.getOrLoad(cacheKey, 20 * 60 * 1000L,
                        () -> provider.series(downloader, ref.id, ref.title));
            }));
        }
        if (futures.isEmpty()) {
            throw new ExtractionException(
                    "هذا المصدر غير مفعّل. فعّله من إعدادات إضافة MoviesHub.");
        }

        String firstError = null;
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        for (int i = 0; i < futures.size(); i++) {
            try {
                final long remaining = Math.max(1000L, deadline - System.nanoTime());
                final SeriesDetails details = futures.get(i).get(remaining,
                        TimeUnit.NANOSECONDS);
                if (details != null) {
                    final SourceUrls.Ref ref = futureRefs.get(i);
                    if (!containsRef(loadedRefs, ref)) {
                        loadedRefs.add(ref);
                        loadedDetails.add(details);
                    }
                }
            } catch (final TimeoutException e) {
                futures.get(i).cancel(true);
                if (firstError == null) {
                    firstError = futureProviders.get(i).displayName()
                            + " لم يستجب في الوقت المناسب.";
                }
            } catch (final ExecutionException e) {
                if (firstError == null) {
                    firstError = messageOf(e.getCause());
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                if (firstError == null) {
                    firstError = "تم إيقاف تحميل المسلسل.";
                }
                break;
            }
        }

        if (loadedDetails.isEmpty()) {
            throw new ExtractionException(firstError != null ? firstError
                    : "لم يتم العثور على حلقات لهذا المسلسل.");
        }

        merge(downloader);
    }

    private void merge(final Downloader downloader) {
        final Set<String> uploaders = new LinkedHashSet<>();
        final Map<String, MergedEpisode> merged = new LinkedHashMap<>();

        for (int i = 0; i < loadedDetails.size(); i++) {
            final SeriesDetails details = loadedDetails.get(i);
            final SourceUrls.Ref ref = loadedRefs.get(i);
            final Provider provider = service.getProvider(ref.providerId);
            final String providerName = provider == null ? ref.providerId
                    : provider.displayName();
            uploaders.add(providerName);

            if (mergedTitle.isEmpty()) {
                final String raw = !Text.empty(details.title) ? details.title : ref.title;
                final String clean = Titles.displayTitle(raw);
                mergedTitle = clean.isEmpty() ? Text.clean(raw) : clean;
            }
            if (mergedPoster.isEmpty() && !Text.empty(details.poster)) {
                mergedPoster = details.poster.trim();
            }
            if (mergedDescription.isEmpty() && !Text.empty(details.description)) {
                mergedDescription = details.description.trim();
            }

            int fallback = 1;
            for (final EpisodeRef ep : details.episodes) {
                if (ep == null || Text.empty(ep.id)) {
                    continue;
                }
                final int season = ep.season > 0 ? ep.season : 1;
                final int number = ep.episode > 0 ? ep.episode : fallback;
                fallback = number + 1;
                final String key = season + "|" + number;
                MergedEpisode group = merged.get(key);
                if (group == null) {
                    group = new MergedEpisode(season, number);
                    merged.put(key, group);
                }
                final String edition = ref.edition == null ? "" : ref.edition;
                final String refKey = providerName + "|" + edition + "|" + ep.id;
                if (group.refKeys.add(refKey)) {
                    group.refs.add(new SourceUrls.Ref(ref.providerId, ep.id, ref.id,
                            ep.title, ep.poster, edition));
                }
                if (group.title.isEmpty() && !Text.empty(ep.title)) {
                    group.title = ep.title.trim();
                }
                if (Text.empty(group.poster) && !Text.empty(ep.poster)) {
                    group.poster = ep.poster.trim();
                }
                if (ep.durationSeconds > group.durationSeconds) {
                    group.durationSeconds = ep.durationSeconds;
                }
                if (group.uploader.isEmpty()) {
                    group.uploader = providerName;
                }
            }
        }

        if (mergedTitle.isEmpty()) {
            final String hint = SourceUrls.titleHint(safeUrl());
            mergedTitle = Text.empty(hint) ? "مسلسل" : Titles.displayTitle(hint);
        }
        if (Text.empty(mergedTitle)) {
            mergedTitle = "مسلسل";
        }
        if (mergedPoster.isEmpty()) {
            final String hint = SourceUrls.posterHint(safeUrl());
            if (!Text.empty(hint)) {
                mergedPoster = hint;
            }
        }
        if (mergedPoster.isEmpty()) {
            for (final MergedEpisode ep : merged.values()) {
                if (!Text.empty(ep.poster)) {
                    mergedPoster = ep.poster;
                    break;
                }
            }
        }
        final StringBuilder names = new StringBuilder();
        for (final String name : uploaders) {
            if (names.length() > 0) {
                names.append(" · ");
            }
            names.append(name);
        }
        mergedUploader = names.toString();

        episodes.addAll(merged.values());
        Collections.sort(episodes, new Comparator<MergedEpisode>() {
            @Override
            public int compare(final MergedEpisode a, final MergedEpisode b) {
                if (a.season != b.season) {
                    return Integer.compare(a.season, b.season);
                }
                return Integer.compare(a.episode, b.episode);
            }
        });
    }

    private String safeUrl() {
        try {
            return getUrl();
        } catch (final Exception e) {
            try {
                return getLinkHandler().getUrl();
            } catch (final Exception ignored) {
                return "";
            }
        }
    }

    private static boolean containsRef(final List<SourceUrls.Ref> list,
                                       final SourceUrls.Ref ref) {
        for (final SourceUrls.Ref present : list) {
            if (present.providerId.equals(ref.providerId)
                    && present.id.equals(ref.id)
                    && present.edition.equals(ref.edition)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String getName() throws ParsingException {
        if (!mergedTitle.isEmpty()) {
            return mergedTitle;
        }
        final String hint = SourceUrls.titleHint(getUrl());
        return Text.empty(hint) ? "مسلسل" : Titles.displayTitle(hint);
    }

    @Override
    public String getThumbnailUrl() {
        if (!mergedPoster.isEmpty()) {
            return mergedPoster;
        }
        final String hint = SourceUrls.posterHint(safeUrl());
        return hint == null ? "" : hint;
    }

    @Override
    public String getUploaderUrl() {
        return "";
    }

    @Override
    public String getUploaderName() {
        return mergedUploader.isEmpty() ? "MoviesHub" : mergedUploader;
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
        return episodes.isEmpty() ? ITEM_COUNT_UNKNOWN : episodes.size();
    }

    @Override
    public InfoItemsPage<StreamInfoItem> getInitialPage()
            throws IOException, ExtractionException {
        final List<StreamInfoItem> items = new ArrayList<>();
        final String showPoster = getThumbnailUrl();
        for (final MergedEpisode episode : episodes) {
            if (episode.refs.isEmpty()) {
                continue;
            }
            final String display = episodeName(episode.season, episode.episode,
                    episode.title);
            final String url = SourceUrls.multiStreamUrl(episode.refs, display);
            final StreamInfoItem item = new StreamInfoItem(getServiceId(), url, display,
                    StreamType.VIDEO_STREAM);
            final String poster = !Text.empty(episode.poster) ? episode.poster : showPoster;
            if (!poster.isEmpty()) {
                item.setThumbnailUrl(poster);
            }
            if (episode.durationSeconds > 0) {
                item.setDuration(episode.durationSeconds);
            }
            item.setUploaderName(!Text.empty(episode.uploader)
                    ? episode.uploader : getUploaderName());
            if (!Text.empty(mergedDescription)) {
                item.setShortDescription(mergedDescription);
            }
            items.add(item);
        }
        return new InfoItemsPage<>(items, null, Collections.emptyList());
    }

    @Override
    public InfoItemsPage<StreamInfoItem> getPage(final Page page) {
        return InfoItemsPage.emptyPage();
    }

    private static String episodeName(final int season, final int episode,
                                      final String rawTitle) {
        final String title = Text.clean(rawTitle);
        final String marker = String.format(Locale.US, "S%02dE%02d", season, episode);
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

    private static final class MergedEpisode {
        final int season;
        final int episode;
        String title = "";
        String poster = "";
        String uploader = "";
        long durationSeconds;
        final List<SourceUrls.Ref> refs = new ArrayList<>();
        final Set<String> refKeys = new LinkedHashSet<>();

        MergedEpisode(final int season, final int episode) {
            this.season = season;
            this.episode = episode;
        }
    }

    private static String messageOf(final Throwable e) {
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
