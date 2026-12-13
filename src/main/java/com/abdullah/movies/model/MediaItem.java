package com.abdullah.movies.model;

/** One search result from a provider. */
public final class MediaItem {

    public static final int MOVIE = 1;
    public static final int SERIES = 2;

    public final String providerId;
    public final String id;
    public final String title;
    public final String poster;
    public final String year;
    public final int kind;
    /** Set for providers that keep a real, fetchable item URL (the legacy MoviesHub worker). */
    public final String directUrl;

    public MediaItem(final String providerId, final String id, final String title,
                     final String poster, final String year, final int kind,
                     final String directUrl) {
        this.providerId = providerId;
        this.id = id;
        this.title = title;
        this.poster = poster;
        this.year = year;
        this.kind = kind;
        this.directUrl = directUrl;
    }
}
