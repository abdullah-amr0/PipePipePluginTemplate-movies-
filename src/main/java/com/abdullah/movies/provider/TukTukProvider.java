package com.abdullah.movies.provider;

import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.util.Html;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;
import com.abdullah.movies.util.Wp;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Response;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TukTukCinema: the page carries a base64 "crypt" link to an Inertia player. Two GETs later
 * the player JSON lists every mirror (StreamRuby, EarnVids, Vidara, Doodstream, Mixdrop...).
 */
public final class TukTukProvider extends WpProvider {

    public static final String ID = "tuktuk";
    public static final String DEFAULT_BASE = "https://www.tuktukcinemas.com";

    private static final Pattern VERSION =
            Pattern.compile("\"version\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern COMPONENT =
            Pattern.compile("\"component\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern CRYPT =
            Pattern.compile("<(?:iframe|div)[^>]*data-crypt=\"([^\"]+)\"[^>]*>",
                    Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    public TukTukProvider(final String baseUrl) {
        super(baseUrl, DEFAULT_BASE);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "TukTuk";
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) throws Exception {
        final String pageUrl = Urls.https(mediaId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط عنصر TukTuk غير صالح.");
        }
        final String html = Http.body(downloader, pageUrl, Wp.headers(base() + "/"));

        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();
        details.title = firstNonEmpty(titleHint, Wp.h1(html), Wp.titleTag(html));
        details.poster = Wp.ogImage(html);
        details.description = Wp.description(html);

        final List<String> embeds = new ArrayList<>();
        final Matcher crypt = CRYPT.matcher(html);
        if (crypt.find()) {
            final String playerUrl = decodeCrypt(Html.attr(crypt.group(0), "data-crypt"));
            if (playerUrl != null) {
                collectMirrors(downloader, playerUrl, pageUrl, embeds);
            }
        }
        embeds.addAll(iframes(html));
        addEmbeds(downloader, embeds, pageUrl, details);
        return details;
    }

    private void collectMirrors(final Downloader downloader, final String playerUrl,
                                final String pageUrl, final List<String> embeds)
            throws Exception {
        final Response first = Http.get(downloader, playerUrl, Wp.headers(pageUrl));
        final String shell = first.responseBody();
        final String finalUrl = Http.finalUrl(first, playerUrl);
        final Matcher versionMatcher = VERSION.matcher(shell);
        final Matcher componentMatcher = COMPONENT.matcher(shell);
        if (!versionMatcher.find() || !componentMatcher.find()) {
            return;
        }
        final String version = versionMatcher.group(1);
        final String component = componentMatcher.group(1).replace("\\/", "/");

        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Requested-With", "XMLHttpRequest");
        headers.put("X-Inertia", "true");
        headers.put("X-Inertia-Version", version);
        headers.put("X-Inertia-Partial-Component", component);
        headers.put("X-Inertia-Partial-Data", "streams");
        headers.put("Accept", "text/html, application/xhtml+xml");
        headers.put("Referer", finalUrl);

        final String json = Http.body(downloader, finalUrl, headers);
        final JsonObject root;
        try {
            root = JsonParser.object().from(json);
        } catch (final Exception e) {
            return;
        }
        final JsonObject props = root.getObject("props");
        final JsonObject streams = props == null ? null : props.getObject("streams");
        final JsonArray data = streams == null ? null : streams.getArray("data");
        if (data == null) {
            return;
        }
        for (int i = 0; i < data.size(); i++) {
            final Object raw = data.get(i);
            if (!(raw instanceof JsonObject)) {
                continue;
            }
            final JsonArray mirrors = ((JsonObject) raw).getArray("mirrors");
            if (mirrors == null) {
                continue;
            }
            for (int j = 0; j < mirrors.size(); j++) {
                final Object mirrorRaw = mirrors.get(j);
                if (!(mirrorRaw instanceof JsonObject)) {
                    continue;
                }
                final JsonObject mirror = (JsonObject) mirrorRaw;
                final String link = Html.absolute(base() + "/",
                        mirror.getString("link", ""));
                if (link != null) {
                    embeds.add(link);
                }
            }
        }
    }

    private static String decodeCrypt(final String raw) {
        if (Text.empty(raw)) {
            return null;
        }
        try {
            final byte[] decoded = Base64.getDecoder().decode(raw.trim());
            final String value = new String(decoded, StandardCharsets.UTF_8).trim();
            return Urls.https(value);
        } catch (final Exception ignored) {
            try {
                final byte[] decoded = Base64.getUrlDecoder().decode(raw.trim());
                return Urls.https(new String(decoded, StandardCharsets.UTF_8).trim());
            } catch (final Exception ignoredAgain) {
                return null;
            }
        }
    }

    private static String firstNonEmpty(final String... values) {
        for (final String value : values) {
            if (!Text.empty(value)) {
                return Html.text(value);
            }
        }
        return "";
    }
}
