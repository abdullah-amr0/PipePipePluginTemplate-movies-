package com.abdullah.movies;

import com.abdullah.movies.model.MediaItem;
import com.abdullah.movies.provider.Provider;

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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Aggregates the search results of every enabled provider.
 *
 * <p>Providers run in parallel and a failing source only contributes to the error list, so a
 * dead mirror never hides the working ones. Series are exposed as playlists, movies as
 * ordinary video items; both open through the synthetic {@link SourceUrls}.</p>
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

        final List<Callable<List<MediaItem>>> tasks = new ArrayList<>();
        for (final Provider provider : providers) {
            tasks.add(() -> provider.search(downloader, query));
        }

        final ExecutorService pool = Executors.newFixedThreadPool(
                Math.max(1, tasks.size()), runnable -> {
                    final Thread thread = new Thread(runnable, "movieshub-search");
                    thread.setDaemon(true);
                    return thread;
                });
        try {
            final List<Future<List<MediaItem>>> futures = pool.invokeAll(tasks, 30,
                    TimeUnit.SECONDS);
            for (int i = 0; i < futures.size(); i++) {
                final Provider provider = providers.get(i);
                final Future<List<MediaItem>> future = futures.get(i);
                if (future.isCancelled()) {
                    errors.add(new ExtractionException(
                            provider.displayName() + " لم يستجب في الوقت المناسب."));
                    continue;
                }
                try {
                    final List<MediaItem> results = future.get();
                    if (results != null) {
                        addItems(provider, results);
                    }
                } catch (final Exception e) {
                    errors.add(new ExtractionException(
                            "تعذّر البحث في " + provider.displayName() + ".", e));
                }
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ExtractionException("تم إيقاف البحث.", e);
        } finally {
            pool.shutdownNow();
        }

        if (items.isEmpty() && !errors.isEmpty()) {
            final Throwable first = errors.get(0);
            throw new ExtractionException(messageOf(first), first);
        }
    }

    private void addItems(final Provider provider, final List<MediaItem> results) {
        final Set<String> seen = new LinkedHashSet<>();
        for (final MediaItem result : results) {
            if (result == null || result.title == null) {
                continue;
            }
            final String key = result.kind + "|" + result.id;
            if (!seen.add(key)) {
                continue;
            }

            final String uploader = provider.displayName()
                    + (result.year == null || result.year.trim().isEmpty()
                    ? "" : " · " + result.year.trim());

            if (result.kind == MediaItem.SERIES) {
                final String url = result.directUrl != null ? result.directUrl
                        : SourceUrls.playlistUrl(provider.id(), result.id, result.title,
                        result.poster);
                final PlaylistInfoItem item = new PlaylistInfoItem(getServiceId(), url,
                        result.title);
                item.setUploaderName(uploader);
                if (result.poster != null && !result.poster.isEmpty()) {
                    item.setThumbnailUrl(result.poster);
                }
                items.add(item);
            } else {
                final String url = result.directUrl != null ? result.directUrl
                        : SourceUrls.streamUrl(provider.id(), result.id, null, result.title);
                final StreamInfoItem item = new StreamInfoItem(getServiceId(), url, result.title,
                        StreamType.VIDEO_STREAM);
                item.setUploaderName(uploader);
                if (result.poster != null && !result.poster.isEmpty()) {
                    item.setThumbnailUrl(result.poster);
                }
                items.add(item);
            }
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
