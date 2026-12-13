package com.abdullah.movies;

import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.linkhandler.LinkHandlerFactory;

import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MoviesStreamLHFactory extends LinkHandlerFactory {

    private static final Pattern MOVIE_PATH = Pattern.compile("^/movie/(\\d+)/?$");

    private final MoviesService service;

    public MoviesStreamLHFactory(final MoviesService service) {
        this.service = service;
    }

    @Override
    public String getId(final String url) throws ParsingException {
        if (SourceUrls.isSourceUrl(url)) {
            try {
                SourceUrls.parseStream(url);
            } catch (final Exception e) {
                throw new ParsingException("Not a MoviesHub item URL: " + url, e);
            }
            // Synthetic source URLs are their own stable ids.
            return url;
        }
        final String path = pathOf(url);
        final Matcher matcher = MOVIE_PATH.matcher(path);
        if (!matcher.matches()) {
            throw new ParsingException("Not a MoviesHub movie URL: " + url);
        }
        return matcher.group(1);
    }

    @Override
    public String getUrl(final String id) throws ParsingException {
        if (SourceUrls.isSourceUrl(id)) {
            try {
                SourceUrls.parseStream(id);
            } catch (final Exception e) {
                throw new ParsingException("Invalid MoviesHub item id: " + id, e);
            }
            return id;
        }
        if (id == null || !id.matches("\\d+")) {
            throw new ParsingException("Invalid MoviesHub movie id: " + id);
        }
        return service.getBaseUrl() + "/movie/" + id;
    }

    @Override
    public boolean onAcceptUrl(final String url) {
        if (url == null) {
            return false;
        }
        if (SourceUrls.isSourceUrl(url)) {
            try {
                final String path = new URI(url).getPath();
                return path != null && path.startsWith("/v/");
            } catch (final Exception e) {
                return false;
            }
        }
        try {
            final URI uri = new URI(url);
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                return false;
            }

            final URI base = new URI(service.getBaseUrl());
            if (base.getHost() == null || uri.getHost() == null
                    || !base.getHost().equalsIgnoreCase(uri.getHost())) {
                return false;
            }

            return MOVIE_PATH.matcher(uri.getPath() == null ? "" : uri.getPath()).matches();
        } catch (final Exception e) {
            return false;
        }
    }

    private static String pathOf(final String url) throws ParsingException {
        try {
            final String path = new URI(url).getPath();
            return path == null ? "" : path;
        } catch (final Exception e) {
            throw new ParsingException("Invalid MoviesHub URL: " + url, e);
        }
    }
}
