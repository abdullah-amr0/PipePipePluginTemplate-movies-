package com.abdullah.movies.resolver;

import java.util.Map;

/** A directly playable stream produced by an embed resolver. */
public final class ResolvedStream {

    public final String url;
    public final String quality;
    public final String server;
    public final Map<String, String> headers;

    public ResolvedStream(final String url, final String quality, final String server,
                          final Map<String, String> headers) {
        this.url = url;
        this.quality = quality;
        this.server = server;
        this.headers = headers;
    }
}
