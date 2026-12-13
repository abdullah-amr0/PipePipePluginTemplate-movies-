package com.abdullah.movies;

import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandlerFactory;

import java.net.URI;

/** Link factory for the playlists that represent series. */
public class MoviesPlaylistLHFactory extends ListLinkHandlerFactory {

    private final MoviesService service;

    public MoviesPlaylistLHFactory(final MoviesService service) {
        this.service = service;
    }

    @Override
    public String getId(final String url) throws ParsingException {
        if (!accept(url)) {
            throw new ParsingException("Not a MoviesHub series URL: " + url);
        }
        try {
            SourceUrls.parsePlaylist(url);
        } catch (final Exception e) {
            throw new ParsingException("Invalid MoviesHub series URL: " + url, e);
        }
        // A full source URL is a stable, self contained id.
        return url;
    }

    @Override
    public String getUrl(final String id) throws ParsingException {
        if (accept(id)) {
            return id;
        }
        throw new ParsingException("Invalid MoviesHub series id: " + id);
    }

    @Override
    public String getUrl(final String id, final java.util.List<org.schabi.newpipe.extractor.search.filter.FilterItem> contentFilters,
                         final java.util.List<org.schabi.newpipe.extractor.search.filter.FilterItem> sortFilters)
            throws ParsingException {
        return getUrl(id);
    }

    @Override
    public boolean onAcceptUrl(final String url) {
        return accept(url);
    }

    private static boolean accept(final String url) {
        if (url == null || !SourceUrls.isSourceUrl(url)) {
            return false;
        }
        try {
            final String path = new URI(url).getPath();
            return path != null && path.startsWith("/l/");
        } catch (final Exception e) {
            return false;
        }
    }
}
