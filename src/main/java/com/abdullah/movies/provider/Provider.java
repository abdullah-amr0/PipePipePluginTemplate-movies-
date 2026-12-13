package com.abdullah.movies.provider;

import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.model.MediaItem;
import com.abdullah.movies.model.SeriesDetails;

import org.schabi.newpipe.extractor.downloader.Downloader;

import java.util.List;

/** One content source behind the single MoviesHub service. */
public interface Provider {

    /** Stable id used in item URLs, never change it after release. */
    String id();

    /** Label shown under search results. */
    String displayName();

    List<MediaItem> search(Downloader downloader, String query) throws Exception;

    /**
     * @param mediaId    movie / episode id
     * @param seriesId   series id for episodes, {@code null} for movies
     * @param titleHint  title carried by the URL, used as a fallback
     */
    MediaDetails load(Downloader downloader, String mediaId, String seriesId,
                      String titleHint) throws Exception;

    SeriesDetails series(Downloader downloader, String seriesId, String titleHint)
            throws Exception;
}
