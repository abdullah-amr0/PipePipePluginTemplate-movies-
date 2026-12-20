package com.abdullah.movies.provider;

import com.abdullah.movies.model.MediaDetails;
import com.abdullah.movies.util.Html;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;
import com.abdullah.movies.util.Wp;

import org.schabi.newpipe.extractor.downloader.Downloader;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * EgyBest (egybesttv.net): WordPress catalogue whose watch page stores every mirror in
 * {@code loadIframe(this, '.../watch/?url=<base64 embed>')} buttons.
 */
public final class EgyBestProvider extends WpProvider {

    public static final String ID = "egybest";
    public static final String DEFAULT_BASE = "https://egybesttv.net";

    private static final Pattern SERVER_CALL = Pattern.compile(
            "loadIframe\\s*\\(\\s*this\\s*,\\s*'([^']+)'\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_PARAM = Pattern.compile(
            "[?&]url=([^&'\"\\s]+)", Pattern.CASE_INSENSITIVE);

    public EgyBestProvider(final String baseUrl) {
        super(baseUrl, DEFAULT_BASE);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "EgyBest";
    }

    @Override
    public MediaDetails load(final Downloader downloader, final String mediaId,
                             final String seriesId, final String titleHint) throws Exception {
        final String pageUrl = Urls.https(mediaId);
        if (pageUrl == null) {
            throw new IllegalArgumentException("رابط عنصر EgyBest غير صالح.");
        }
        final String html = Http.body(downloader, pageUrl, Wp.headers(pageUrl));

        final MediaDetails details = new MediaDetails();
        details.uploader = displayName();
        details.title = firstNonEmpty(titleHint, Wp.h1(html), Wp.titleTag(html));
        details.poster = Wp.ogImage(html);
        details.description = Wp.description(html);

        final List<String> embeds = new ArrayList<>();
        final Matcher servers = SERVER_CALL.matcher(html == null ? "" : html);
        while (servers.find()) {
            final String call = Html.decode(servers.group(1));
            String embed = call;
            final Matcher param = URL_PARAM.matcher(call);
            if (param.find()) {
                embed = decodeEmbed(Urls.decode(param.group(1)));
            }
            final String url = Urls.https(embed);
            if (url != null && !embeds.contains(url)) {
                embeds.add(url);
            }
        }
        embeds.addAll(iframes(html));
        addEmbeds(downloader, embeds, pageUrl, details);
        return details;
    }

    /** The server buttons carry base64(embed URL); tolerate URL-safe and missing padding. */
    private static String decodeEmbed(final String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim();
        if (value.regionMatches(true, 0, "https://", 0, 8)) {
            return value;
        }
        final String lower = value.toLowerCase(Locale.ROOT);
        try {
            final Base64.Decoder decoder = lower.contains("-") || lower.contains("_")
                    ? Base64.getUrlDecoder() : Base64.getDecoder();
            final int pad = (4 - value.length() % 4) % 4;
            if (pad > 0) {
                value = value + "====".substring(0, pad);
            }
            final String decoded = new String(decoder.decode(value), StandardCharsets.UTF_8).trim();
            return decoded.regionMatches(true, 0, "https://", 0, 8)
                    || decoded.regionMatches(true, 0, "http://", 0, 7) ? decoded : "";
        } catch (final Exception e) {
            return "";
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
