package com.abdullah.movies.model;

import java.util.ArrayList;
import java.util.List;

/** Metadata and episode list of a series (shown as a playlist in PipePipe). */
public final class SeriesDetails {

    public String title;
    public String description;
    public String poster;
    public String uploader;
    public final List<EpisodeRef> episodes = new ArrayList<>();
}
