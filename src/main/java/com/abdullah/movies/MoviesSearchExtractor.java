package com.abdullah.movies;

import com.abdullah.movies.model.MediaItem;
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
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler;
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem;
import org.schabi.newpipe.extractor.search.SearchExtractor;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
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
 * Aggregates every enabled provider and merges the same movie/series into one result.
 *
 * <p>Each merged item's synthetic URL carries every provider/edition ref for that title;
 * the stream/playlist extractors then expose all of them together as switchable source and
 * audio tracks. Series are playlists, movies are ordinary video items.</p>
 */
public class MoviesSearchExtractor extends SearchExtractor {

    private final List<InfoItem> items = new ArrayList<>();
    private final List<Throwable> errors = new ArrayList<>();

    public MoviesSearchExtractor(final StreamingService service,
                                 final SearchQueryHandler queryHandler) {
        super(service, queryHandler);
    }

    @Override
    public void onFetchPage(final Downloader downloader) throws IOException, ExtractionException {
        items.clear();
        errors.clear();

        final MoviesService service = getService() instanceof MoviesService
                ? (MoviesService) getService() : null;
        if (service == null) {
            throw new ExtractionException("خدمة MoviesHub غير متاحة.");
        }
        final List<Provider> providers = service.getProviders();
        final String query = getSearchString();
        if (query == null || query.trim().isEmpty()) {
            return;
        }
        if (providers.isEmpty()) {
            throw new ExtractionException(
                    "كل المصادر معطّلة. فعّل مصدرًا واحدًا على الأقل من إعدادات إضافة MoviesHub.");
        }

        final List<Future<List<MediaItem>>> futures = new ArrayList<>();
        for (final Provider provider : providers) {
            final String cacheKey = "search|" + provider.id() + "|" + query;
            futures.add(Parallel.submit(() -> Cache.getOrLoad(cacheKey, 5 * 60 * 1000L,
                    () -> provider.search(downloader, query))));
        }

        // Providers run in parallel. Wait long enough for the slower Arabic sites so all
        // sources land in the same unified results instead of being dropped early.
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        final List<List<MediaItem>> perProvider = new ArrayList<>();
        for (int i = 0; i < futures.size(); i++) {
            final Provider provider = providers.get(i);
            final Future<List<MediaItem>> future = futures.get(i);
            final long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                errors.add(new ExtractionException(
                        provider.displayName() + " لم يستجب في الوقت المناسب."));
                perProvider.add(Collections.emptyList());
                continue;
            }
            try {
                final List<MediaItem> results = future.get(remaining, TimeUnit.NANOSECONDS);
                perProvider.add(results == null ? Collections.emptyList() : results);
            } catch (final TimeoutException e) {
                errors.add(new ExtractionException(
                        provider.displayName() + " لم يستجب في الوقت المناسب."));
                perProvider.add(Collections.emptyList());
            } catch (final ExecutionException e) {
                errors.add(new ExtractionException(
                        "تعذّر البحث في " + provider.displayName() + ".", e.getCause()));
                perProvider.add(Collections.emptyList());
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ExtractionException("تم إيقاف البحث.", e);
            }
        }

        mergeProviders(providers, perProvider);

        if (items.isEmpty() && !errors.isEmpty()) {
            final Throwable first = errors.get(0);
            throw new ExtractionException(messageOf(first), first);
        }
    }

    /** Clusters matching titles across providers and builds one item per cluster. */
    private void mergeProviders(final List<Provider> providers,
                                final List<List<MediaItem>> perProvider) {
        final List<Cluster> clusters = new ArrayList<>();
        for (int p = 0; p < perProvider.size(); p++) {
            final Provider provider = providers.get(p);
            final List<MediaItem> results = perProvider.get(p);
            for (final MediaItem result : results) {
                if (result == null || Text.empty(result.title) || Text.empty(result.id)) {
                    continue;
                }
                final String key = Titles.key(result.title);
                if (key.isEmpty()) {
                    continue;
                }
                final String year = Text.empty(result.year)
                        ? Titles.year(result.title) : result.year.trim();
                final Cluster cluster = findCluster(clusters, result.kind, key, year);
                final String edition = Titles.edition(result.title);
                final String refKey = provider.id() + "|" + result.id + "|" + edition;
                if (cluster.refs.containsKey(refKey)) {
                    continue;
                }
                final String display = Titles.displayTitle(result.title);
                if (cluster.display.isEmpty()) {
                    cluster.display = display.isEmpty() ? Text.clean(result.title) : display;
                }
                if (Text.empty(cluster.poster) && !Text.empty(result.poster)) {
                    cluster.poster = result.poster;
                }
                if (Text.empty(cluster.year) && !Text.empty(year)) {
                    cluster.year = year;
                }
                cluster.providers.put(provider.id(), provider.displayName());
                cluster.refs.put(refKey, new SourceUrls.Ref(provider.id(), result.id, null,
                        result.title, result.poster, edition));
            }
        }

        for (final Cluster cluster : clusters) {
            if (cluster.refs.isEmpty()) {
                continue;
            }
            final List<SourceUrls.Ref> refs = new ArrayList<>(cluster.refs.values());
            final String uploader = uploaderOf(cluster);
            final String title = cluster.display.isEmpty() ? "Untitled" : cluster.display;
            if (cluster.kind == MediaItem.SERIES) {
                final String url = SourceUrls.multiPlaylistUrl(refs, title, cluster.poster);
                final PlaylistInfoItem item = new PlaylistInfoItem(getServiceId(), url, title);
                item.setUploaderName(uploader);
                if (!Text.empty(cluster.poster)) {
                    item.setThumbnailUrl(cluster.poster);
                }
                items.add(item);
            } else {
                final String url = SourceUrls.multiStreamUrl(refs, title);
                final StreamInfoItem item = new StreamInfoItem(getServiceId(), url, title,
                        StreamType.VIDEO_STREAM);
                item.setUploaderName(uploader);
                if (!Text.empty(cluster.poster)) {
                    item.setThumbnailUrl(cluster.poster);
                }
                items.add(item);
            }
        }
    }

    private static Cluster findCluster(final List<Cluster> clusters, final int kind,
                                       final String key, final String year) {
        Cluster emptyYear = null;
        for (final Cluster cluster : clusters) {
            if (cluster.kind != kind || !cluster.baseKey.equals(key)) {
                continue;
            }
            if (!Text.empty(year) && year.equals(cluster.year)) {
                return cluster;
            }
            if (Text.empty(cluster.year) && emptyYear == null) {
                emptyYear = cluster;
            }
            if (Text.empty(year) && cluster.year.isEmpty()) {
                return cluster;
            }
        }
        if (emptyYear != null) {
            return emptyYear;
        }
        // A result without a year cannot contradict an existing cluster of the same title,
        // so fold it into the first same-title cluster instead of creating a duplicate.
        if (Text.empty(year)) {
            for (final Cluster cluster : clusters) {
                if (cluster.kind == kind && cluster.baseKey.equals(key)) {
                    return cluster;
                }
            }
        }
        final Cluster cluster = new Cluster(kind, key, Text.empty(year) ? "" : year);
        clusters.add(cluster);
        return cluster;
    }

    private static String uploaderOf(final Cluster cluster) {
        final List<String> names = new ArrayList<>();
        for (final String name : cluster.providers.values()) {
            if (!names.contains(name)) {
                names.add(name);
            }
        }
        final String sources;
        if (names.size() == 1) {
            sources = names.get(0);
        } else {
            final StringBuilder sb = new StringBuilder();
            sb.append(names.size()).append(" مصادر");
            final int shown = Math.min(names.size(), 4);
            if (shown > 0) {
                sb.append(" · ");
                for (int i = 0; i < shown; i++) {
                    if (i > 0) {
                        sb.append(" · ");
                    }
                    sb.append(names.get(i));
                }
                if (names.size() > shown) {
                    sb.append(" +").append(names.size() - shown);
                }
            }
            sources = sb.toString();
        }
        return Text.empty(cluster.year) ? sources : sources + " · " + cluster.year;
    }

    private static final class Cluster {
        final int kind;
        final String baseKey;
        String display = "";
        String poster;
        String year;
        final Map<String, SourceUrls.Ref> refs = new LinkedHashMap<>();
        final Map<String, String> providers = new LinkedHashMap<>();

        Cluster(final int kind, final String baseKey, final String year) {
            this.kind = kind;
            this.baseKey = baseKey;
            this.year = year == null ? "" : year;
        }
    }

    @Override
    protected ListExtractor.InfoItemsPage<InfoItem> getInitialPageInternal() {
        return new ListExtractor.InfoItemsPage<>(items, null,
                Collections.unmodifiableList(new ArrayList<>(errors)));
    }

    @Override
    protected ListExtractor.InfoItemsPage<InfoItem> getPageInternal(final Page page) {
        return ListExtractor.InfoItemsPage.emptyPage();
    }

    private static String messageOf(final Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getMessage() == null) {
            current = current.getCause();
        }
        final String message = current.getMessage();
        return message == null || message.trim().isEmpty()
                ? "لم يستجب أي مصدر للبحث. تحقق من اتصالك ثم حاول مجددًا."
                : message;
    }
}
