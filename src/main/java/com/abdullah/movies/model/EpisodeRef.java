package com.abdullah.movies.model;

/** An episode inside a {@link SeriesDetails}. */
public final class EpisodeRef {

    public final String id;
    public final String seriesId;
    public final String title;
    public final String poster;
    public final int season;
    public final int episode;
    public final long durationSeconds;

    public EpisodeRef(final String id, final String seriesId, final String title,
                      final String poster, final int season, final int episode,
                      final long durationSeconds) {
        this.id = id;
        this.seriesId = seriesId;
        this.title = title;
        this.poster = poster;
        this.season = season;
        this.episode = episode;
        this.durationSeconds = durationSeconds;
    }
}
