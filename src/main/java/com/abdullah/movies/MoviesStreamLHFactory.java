package com.abdullah.movies;
import org.schabi.newpipe.extractor.linkhandler.LinkHandlerFactory;
import java.util.Objects;
public class MoviesStreamLHFactory extends LinkHandlerFactory {
    private final MoviesService service;
    public MoviesStreamLHFactory(MoviesService service) { this.service = service; }
    @Override public String getId(String url) { return url.substring(url.lastIndexOf("/") + 1); }
    @Override public String getUrl(String id) { return service.getBaseUrl() + "/movie/" + id; }
    @Override public boolean onAcceptUrl(String url) { return Objects.nonNull(url) && url.contains("/movie/"); }
}
