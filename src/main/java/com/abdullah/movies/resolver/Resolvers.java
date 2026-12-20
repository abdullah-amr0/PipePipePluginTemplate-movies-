package com.abdullah.movies.resolver;

import com.abdullah.movies.util.Html;
import com.abdullah.movies.util.Http;
import com.abdullah.movies.util.JsUnpacker;
import com.abdullah.movies.util.Text;
import com.abdullah.movies.util.Urls;

import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Response;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Resolves the file hosts used by the Arabic providers. */
public final class Resolvers {

    private static final Pattern PASS_PATH =
            Pattern.compile("/pass_md5/[A-Za-z0-9._~/%+-]+");
    private static final Pattern TITLE = Pattern.compile(
            "<title[^>]*>(.*?)</title>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final String ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private static final SecureRandom RANDOM = new SecureRandom();

    private Resolvers() {
    }

    public static boolean supported(final String embedUrl) {
        final String host = Urls.hostOf(embedUrl);
        return host != null && (host.contains("dood")
                || host.contains("my3cloud")
                || host.contains("playmogo")
                || host.contains("luluvdo")
                || host.contains("audinifer")
                || host.contains("hgcloud")
                || host.contains("mixdrop")
                || host.contains("mxdrop")
                || host.contains("1xdrop")
                || host.contains("updown")
                || host.contains("vidmoly")
                || host.contains("voe")
                || host.contains("filemoon")
                || host.contains("byse")
                || host.contains("vidara")
                || host.contains("f75s")
                || host.contains("streamtape")
                || host.contains("uqload")
                || host.contains("mp4upload")
                || host.contains("vidoza")
                || host.contains("1vid")
                || host.contains("mp4plus")
                || host.contains("anafast")
                || host.contains("vidoba")
                || host.contains("vidspeed")
                || host.contains("vidtube")
                || host.contains("okstream")
                || host.contains("streamruby")
                || host.contains("earnvids")
                || host.contains("lolololu")
                || host.contains("lulustream")
                || host.contains("d0o0d")
                || host.contains("fastvip")
                || host.contains("vidhide")
                || host.contains("callistanise")
                || host.contains("streamhg")
                || host.contains("minochinos")
                || host.contains("morencius")
                || host.contains("streamwish")
                || host.contains("topcineema")
                || host.contains("topcinemaa")
                || host.contains("mycima-my"));
    }

    /**
     * Resolves several embeds in parallel.
     *
     * @param max maximum number of playable streams returned
     */
    public static List<ResolvedStream> resolve(final Downloader downloader,
                                               final List<String> embedUrls,
                                               final int max) {
        return resolve(downloader, embedUrls, max, null);
    }

    /**
     * @param pageReferer page that embedded the host; several players (down.vidtube.one)
     *                    reject requests with any other Referer
     */
    public static List<ResolvedStream> resolve(final Downloader downloader,
                                               final List<String> embedUrls,
                                               final int max,
                                               final String pageReferer) {
        final List<String> unique = new ArrayList<>(new LinkedHashSet<>(embedUrls));
        final int count = Math.min(unique.size(), Math.max(1, max));
        final List<Callable<ResolvedStream>> tasks = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            final String embed = unique.get(i);
            tasks.add(() -> resolveOne(downloader, embed, pageReferer));
        }

        final List<ResolvedStream> streams = new ArrayList<>();
        final ExecutorService pool = Executors.newFixedThreadPool(
                Math.min(6, Math.max(1, tasks.size())), runnable -> {
                    final Thread thread = new Thread(runnable, "movieshub-resolver");
                    thread.setDaemon(true);
                    return thread;
                });
        try {
            final List<Future<ResolvedStream>> futures = pool.invokeAll(tasks, 12, TimeUnit.SECONDS);
            for (final Future<ResolvedStream> future : futures) {
                try {
                    if (!future.isCancelled()) {
                        final ResolvedStream stream = future.get();
                        if (stream != null) {
                            streams.add(stream);
                        }
                    }
                } catch (final Exception ignored) {
                    // a dead host must not hide the other servers
                }
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        return streams;
    }

    private static ResolvedStream resolveOne(final Downloader downloader, final String embed,
                                             final String pageReferer)
            throws Exception {
        final String host = Urls.hostOf(embed);
        if (host == null) {
            return null;
        }
        if (host.contains("topcineema") || host.contains("topcinemaa")) {
            return topCinemaWrapper(downloader, embed, pageReferer);
        }
        if (host.contains("mixdrop") || host.contains("mxdrop")
                || host.contains("1xdrop")) {
            return mixdrop(downloader, embed);
        }
        if (host.contains("dood") || host.contains("my3cloud")
                || host.contains("playmogo") || host.contains("luluvdo")
                || host.contains("lulustream") || host.contains("d0o0d")
                || host.contains("audinifer") || host.contains("hgcloud")) {
            return doodstream(downloader, embed);
        }
        if (host.contains("1vid") || host.contains("mp4plus")
                || host.contains("anafast") || host.contains("vidoba")
                || host.contains("vidspeed") || host.contains("vidtube")
                || host.contains("okstream") || host.contains("streamruby")
                || host.contains("earnvids") || host.contains("lolololu")) {
            return onevid(downloader, embed, pageReferer);
        }
        if (host.contains("updown")) {
            return updown(downloader, embed);
        }
        if (host.contains("streamwish") || host.contains("topcineema")
                || host.contains("topcinemaa")) {
            return streamhg(downloader, embed, pageReferer);
        }
        if (host.contains("streamtape")) {
            return streamtape(downloader, embed);
        }
        if (host.contains("vidmoly")) {
            return vidmoly(downloader, embed);
        }
        if (host.contains("voe")) {
            return voe(downloader, embed);
        }
        if (host.contains("filemoon") || host.contains("byse")
                || host.contains("vidara") || host.contains("f75s")) {
            return filemoon(downloader, embed, "Filemoon");
        }
        if (host.contains("uqload")) {
            return uqload(downloader, embed);
        }
        if (host.contains("mp4upload")) {
            return mp4upload(downloader, embed);
        }
        if (host.contains("vidoza")) {
            return vidoza(downloader, embed);
        }
        if (host.contains("mycima-my")) {
            return mycimaWrapper(downloader, embed, pageReferer);
        }
        if (host.contains("fastvip") || host.contains("vidhide")
                || host.contains("callistanise") || host.contains("streamhg")
                || host.contains("minochinos") || host.contains("morencius")) {
            return streamhg(downloader, embed, pageReferer);
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Doodstream
    // ------------------------------------------------------------------

    private static ResolvedStream doodstream(final Downloader downloader, final String embedUrl)
            throws Exception {
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Referer", "https://" + Urls.hostOf(embedUrl) + "/");
        final Response page = Http.get(downloader, embedUrl, headers);
        final String html = page.responseBody();
        if (looksBlocked(html)) {
            throw new IllegalStateException("Doodstream is blocked");
        }
        final String embedFinal = Http.finalUrl(page, embedUrl);
        final Matcher matcher = PASS_PATH.matcher(html);
        if (!matcher.find()) {
            throw new IllegalStateException("Doodstream pass token not found");
        }
        final String passPath = matcher.group();
        final String token = passPath.substring(passPath.lastIndexOf('/') + 1);
        final String origin = Http.origin(embedFinal);
        if (origin.isEmpty()) {
            throw new IllegalStateException("Doodstream origin not found");
        }

        final Map<String, String> passHeaders = new LinkedHashMap<>();
        passHeaders.put("Referer", embedFinal);
        final String base = Http.body(downloader, origin + passPath, passHeaders).trim();
        if (base.isEmpty() || base.contains("<") || Urls.https(base) == null) {
            throw new IllegalStateException("Doodstream did not return a base URL");
        }

        final StringBuilder suffix = new StringBuilder(10);
        for (int i = 0; i < 10; i++) {
            suffix.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        final String url = base + suffix + "?token=" + token
                + "&expiry=" + System.currentTimeMillis();

        final Map<String, String> streamHeaders = new LinkedHashMap<>();
        streamHeaders.put("Referer", Http.origin(embedFinal) + "/");
        streamHeaders.put("User-Agent", Http.CHROME_UA);
        return new ResolvedStream(Urls.https(url), qualityOf(html), "Doodstream",
                streamHeaders);
    }

    // ------------------------------------------------------------------
    // 1vid family / StreamRuby / EarnVids
    // ------------------------------------------------------------------

    /**
     * The Arabic scene uses one player script across many domains: 1vid, MP4Plus, AnaFast,
     * Vidoba, VidSpeed, VideoTube, OkStream, StreamRuby and EarnVids. Some return a direct
     * {@code sources} array, others a packed one. Both are handled here.
     */
    private static ResolvedStream onevid(final Downloader downloader, final String embedUrl,
                                         final String pageReferer) throws Exception {
        final Map<String, String> headers = new LinkedHashMap<>();
        final String pageOrigin = pageReferer == null ? "" : Http.origin(pageReferer);
        final String embedOrigin = Http.origin(embedUrl);
        final String referer = pageOrigin.isEmpty() ? embedOrigin + "/" : pageOrigin + "/";
        headers.put("Referer", referer);
        headers.put("Accept-Language", "ar,en;q=0.8");
        headers.put("User-Agent", Http.CHROME_UA);

        Response response = fetchWithReferer(downloader, embedUrl, headers);
        String usedUrl = embedUrl;
        if (!isPlayerResponse(response)) {
            final String mirror = mirrorUrl(embedUrl);
            if (mirror != null) {
                final Response retry = fetchWithReferer(downloader, mirror, headers);
                if (isPlayerResponse(retry)) {
                    response = retry;
                    usedUrl = mirror;
                }
            }
        }
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new IllegalStateException("Host rejected the request ("
                    + response.responseCode() + ")");
        }
        final String html = response.responseBody();
        if (looksBlocked(html)) {
            throw new IllegalStateException("Host is blocked");
        }
        final String embedFinal = Http.finalUrl(response, usedUrl);
        final String decoded = unpackOrHtml(html);

        String url = find(decoded,
                "file\\s*:\\s*[\"']([^\"']+\\.m3u8[^\"']*)[\"']",
                "(https?://[^\"'\\s<>]+\\.m3u8[^\"'\\s<>]*)");

        String quality = "";
        if (url == null) {
            final Matcher sources = Pattern.compile(
                    "file\\s*:\\s*[\"']([^\"']+\\.mp4[^\"']*)[\"']"
                            + "(?:\\s*,\\s*label\\s*:\\s*[\"']([^\"']*)[\"'])?",
                    Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(decoded);
            int best = -1;
            while (sources.find()) {
                final String candidate = sources.group(1);
                final String label = sources.group(2) == null ? "" : sources.group(2);
                final int height = Text.height(label);
                if (height > best) {
                    best = height;
                    url = candidate;
                    quality = label;
                }
            }
        }
        if (url == null) {
            url = find(decoded, "(https?://[^\"'\\s<>]+\\.mp4[^\"'\\s<>]*)");
        }
        if (url == null) {
            throw new IllegalStateException("Player file URL not found");
        }
        url = url.replace("\\/", "/");

        final String host = Urls.hostOf(usedUrl);
        final Map<String, String> streamHeaders = new LinkedHashMap<>();
        streamHeaders.put("Referer", pageOrigin.isEmpty()
                ? Http.origin(embedFinal) + "/" : pageOrigin + "/");
        streamHeaders.put("User-Agent", Http.CHROME_UA);
        if (Text.empty(quality)) {
            quality = qualityOf(html);
        }
        if (Text.empty(quality)) {
            quality = "Auto";
        }
        return new ResolvedStream(Urls.https(url), quality, serverName(host), streamHeaders);
    }

    /** Some of these hosts only accept an empty Referer, others only the site's. */
    private static Response fetchWithReferer(final Downloader downloader, final String url,
                                             final Map<String, String> headers)
            throws Exception {
        Response response = Http.get(downloader, url, headers);
        final int code = response.responseCode();
        if (code == 401 || code == 403 || code == 429) {
            final Map<String, String> retryHeaders = new LinkedHashMap<>(headers);
            retryHeaders.remove("Referer");
            response = Http.get(downloader, url, retryHeaders);
        }
        return response;
    }

    private static boolean isPlayerResponse(final Response response) {
        if (response == null || response.responseCode() < 200
                || response.responseCode() >= 300) {
            return false;
        }
        final String body = response.responseBody();
        if (body == null) {
            return false;
        }
        return body.contains(".m3u8") || body.contains("jwplayer")
                || body.contains("file:") || body.contains("sources")
                || body.contains("eval(function(p,a,c,k,e,d)");
    }

    /** Domains that are dead mirrors of the same player script. */
    private static String mirrorUrl(final String embedUrl) {
        final String host = Urls.hostOf(embedUrl);
        if (host == null) {
            return null;
        }
        if (host.contains("anafast") && !host.contains("anafast.space")) {
            return embedUrl.replaceFirst("//[^/]+", "//anafast.space");
        }
        return null;
    }

    private static String serverName(final String host) {
        if (host == null) {
            return "Player";
        }
        if (host.contains("streamruby")) {
            return "StreamRuby";
        }
        if (host.contains("earnvids") || host.contains("lolololu")) {
            return "EarnVids";
        }
        if (host.contains("1vid")) {
            return "1Vid";
        }
        if (host.contains("mp4plus")) {
            return "MP4Plus";
        }
        if (host.contains("anafast")) {
            return "AnaFast";
        }
        if (host.contains("vidoba")) {
            return "Vidoba";
        }
        if (host.contains("vidspeed")) {
            return "VidSpeed";
        }
        if (host.contains("vidtube")) {
            return "VideoTube";
        }
        if (host.contains("okstream")) {
            return "OkStream";
        }
        return host;
    }

    // ------------------------------------------------------------------
    // StreamHG family (fastvip, VidHidePlus, Callistanise, StreamHG)
    // ------------------------------------------------------------------

    /**
     * These hosts share the StreamHG packed JWPlayer. The packed script contains a
     * {@code links} object with hls2/hls3/hls4 variants; one is usually a master.txt and
     * another a master.m3u8. Some of the relative CDN paths expire or return 502, so the
     * candidates are probed and the first working playlist is returned.
     */
    private static ResolvedStream streamhg(final Downloader downloader, final String embedUrl,
                                           final String pageReferer) throws Exception {
        final Map<String, String> headers = new LinkedHashMap<>();
        final String pageOrigin = pageReferer == null ? "" : Http.origin(pageReferer);
        final String embedOrigin = Http.origin(embedUrl);
        final String referer = pageOrigin.isEmpty() ? embedOrigin + "/" : pageOrigin + "/";
        headers.put("Referer", referer);
        headers.put("Accept-Language", "ar,en;q=0.8");
        headers.put("User-Agent", Http.CHROME_UA);

        final Response response = fetchWithReferer(downloader, embedUrl, headers);
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new IllegalStateException("StreamHG host rejected the request ("
                    + response.responseCode() + ")");
        }
        final String html = response.responseBody();
        if (looksBlocked(html)) {
            throw new IllegalStateException("StreamHG is blocked");
        }
        final String embedFinal = Http.finalUrl(response, embedUrl);
        final String decoded = unpackOrHtml(html);

        final Map<String, String> links = new LinkedHashMap<>();
        final Matcher matcher = Pattern.compile(
                "[\"']?(hls\\d+)[\"']?\\s*:\\s*[\"']([^\"']+)[\"']",
                Pattern.CASE_INSENSITIVE).matcher(decoded);
        while (matcher.find()) {
            final String value = unescape(matcher.group(2));
            links.put(matcher.group(1).toLowerCase(java.util.Locale.ROOT), value);
        }

        final Map<String, String> streamHeaders = new LinkedHashMap<>();
        final String finalOrigin = Http.origin(embedFinal);
        streamHeaders.put("Referer", (finalOrigin.isEmpty() ? embedOrigin : finalOrigin) + "/");
        streamHeaders.put("User-Agent", Http.CHROME_UA);

        String chosen = null;
        final boolean wish = Urls.hostOf(embedUrl) != null
                && Urls.hostOf(embedUrl).contains("streamwish");
        final String[] candidates = wish
                ? new String[]{"hls4", "hls2", "hls3"} : new String[]{"hls3", "hls2", "hls4"};
        for (final String key : candidates) {
            final String raw = links.get(key);
            if (raw == null) {
                continue;
            }
            final String url = Urls.resolve(embedFinal, raw);
            if (url == null) {
                continue;
            }
            if (chosen == null) {
                chosen = url;
            }
            try {
                final Response probe = Http.get(downloader, url, streamHeaders);
                final String body = probe.responseBody();
                if (probe.responseCode() >= 200 && probe.responseCode() < 300
                        && body != null && (body.contains("#EXTM3U") || body.contains(".mp4"))) {
                    chosen = url;
                    break;
                }
            } catch (final Exception ignored) {
                // try the next CDN variant
            }
        }
        if (chosen == null) {
            chosen = find(decoded,
                    "sources\\s*:\\s*\\[\\s*\\{[^}]*file\\s*:\\s*[\"']([^\"']+)",
                    "file\\s*:\\s*[\"']([^\"']+\\.(?:m3u8|mp4)[^\"']*)",
                    "(https?://[^\"'\\s<>]+\\.m3u8[^\"'\\s<>]*)");
        }
        if (chosen == null) {
            throw new IllegalStateException("StreamHG file URL not found");
        }
        chosen = Urls.resolve(embedFinal, chosen);
        final String host = Urls.hostOf(embedUrl);
        final String server = host != null && host.contains("streamwish")
                ? "StreamWish" : "StreamHG";
        return new ResolvedStream(Urls.https(chosen), qualityOf(html), server,
                streamHeaders);
    }

    /**
     * TopCinema's play.php wrapper simply embeds the real host in an iframe. Fetch the
     * wrapper, read the iframe, and resolve it with the wrapper's origin as Referer.
     */
    private static ResolvedStream topCinemaWrapper(final Downloader downloader,
                                                   final String embedUrl,
                                                   final String pageReferer) throws Exception {
        final Map<String, String> headers = new LinkedHashMap<>();
        final String referer = Text.empty(pageReferer)
                ? Http.origin(embedUrl) + "/" : pageReferer;
        headers.put("Referer", referer);
        headers.put("User-Agent", Http.CHROME_UA);
        final Response response = Http.get(downloader, embedUrl, headers);
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new IllegalStateException("TopCinema wrapper rejected the request");
        }
        final String finalUrl = Http.finalUrl(response, embedUrl);
        final String html = response.responseBody();
        final String src = find(html, "<iframe[^>]*src=[\"']([^\"']+)[\"']");
        if (src == null) {
            throw new IllegalStateException("TopCinema wrapper iframe not found");
        }
        final String inner = Urls.https(Urls.resolve(finalUrl, src));
        if (inner == null || inner.equals(Urls.https(embedUrl))) {
            throw new IllegalStateException("TopCinema wrapper iframe missing");
        }
        return resolveOne(downloader, inner, Http.origin(finalUrl) + "/");
    }

    // ------------------------------------------------------------------
    // MyCima wrapper (mycima-my.com?mycimafsd=... / ?edn_player=...)
    // ------------------------------------------------------------------

    /**
     * WeCima hides several of its servers behind an ArtPlayer wrapper on mycima-my.com.
     * The base64 {@code mycimafsd} parameter is decoded server side into a page that sets
     * {@code const videoUrl = "..."} (an mp4 or a master.txt/master.m3u8 playlist).
     */
    private static ResolvedStream mycimaWrapper(final Downloader downloader,
                                                final String embedUrl,
                                                final String pageReferer) throws Exception {
        final Map<String, String> headers = new LinkedHashMap<>();
        final String referer = Text.empty(pageReferer)
                ? Http.origin(embedUrl) + "/" : pageReferer;
        headers.put("Referer", referer);
        headers.put("Accept-Language", "ar,en;q=0.8");
        final Response response = Http.get(downloader, embedUrl, headers);
        if (response.responseCode() < 200 || response.responseCode() >= 300) {
            throw new IllegalStateException("MyCima wrapper rejected the request");
        }
        final String html = response.responseBody();
        if (looksBlocked(html)) {
            throw new IllegalStateException("MyCima wrapper is blocked");
        }
        final String finalUrl = Http.finalUrl(response, embedUrl);
        final String decoded = unpackOrHtml(html);
        String url = find(decoded,
                "videoUrl\\s*=\\s*[\"']([^\"']+)[\"']",
                "videoUrl\\s*:\\s*[\"']([^\"']+)[\"']",
                "url\\s*:\\s*[\"']([^\"']+\\.(?:m3u8|txt|mp4)[^\"']*)[\"']");
        if (url == null) {
            throw new IllegalStateException("MyCima wrapper video URL not found");
        }
        url = Urls.resolve(finalUrl, unescape(url));
        final Map<String, String> streamHeaders = new LinkedHashMap<>();
        final String origin = Http.origin(finalUrl);
        streamHeaders.put("Referer", origin + "/");
        streamHeaders.put("User-Agent", Http.CHROME_UA);
        return new ResolvedStream(Urls.https(url), qualityOf(html), "MyCima",
                streamHeaders);
    }

    private static String unescape(final String value) {
        if (value == null) {
            return null;
        }
        String out = value.trim().replace("\\/", "/");
        out = out.replace("\\u0026", "&").replace("\\u0026amp;", "&")
                .replace("\\u003d", "=").replace("\\u002F", "/")
                .replace("\\u002f", "/").replace("\\u003A", ":")
                .replace("\\u003a", ":").replace("&amp;", "&");
        return out;
    }

    // ------------------------------------------------------------------
    // UpDown (Wecima's main direct-file host)
    // ------------------------------------------------------------------

    private static ResolvedStream updown(final Downloader downloader, final String embedUrl)
            throws Exception {
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Referer", "https://" + Urls.hostOf(embedUrl) + "/");
        final Response response = Http.get(downloader, embedUrl, headers);
        final String html = response.responseBody();
        if (looksBlocked(html)) {
            throw new IllegalStateException("UpDown is blocked");
        }
        final String embedFinal = Http.finalUrl(response, embedUrl);
        final String unpacked = JsUnpacker.unpack(html);
        final String script = unpacked == null ? html : unpacked;

        String url = JsUnpacker.find(script,
                "file\\s*:\\s*[\"'](https?://[^\"']+\\.mp4[^\"']*)[\"']");
        if (url == null) {
            url = JsUnpacker.find(script, "(https?://[^\"'\\s<>]+\\.mp4[^\"'\\s<>]*)");
        }
        if (url == null) {
            throw new IllegalStateException("UpDown file URL not found");
        }

        final Map<String, String> streamHeaders = new LinkedHashMap<>();
        streamHeaders.put("Referer", Http.origin(embedFinal) + "/");
        streamHeaders.put("User-Agent", Http.CHROME_UA);
        return new ResolvedStream(Urls.https(url), qualityOf(html), "UpDown",
                streamHeaders);
    }

    // ------------------------------------------------------------------
    // Mixdrop
    // ------------------------------------------------------------------

    private static ResolvedStream mixdrop(final Downloader downloader, final String embedUrl)
            throws Exception {
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Referer", "https://" + Urls.hostOf(embedUrl) + "/");
        final Response response = Http.get(downloader, embedUrl, headers);
        final String html = response.responseBody();
        if (looksBlocked(html)) {
            throw new IllegalStateException("Mixdrop is blocked");
        }
        final String embedFinal = Http.finalUrl(response, embedUrl);

        String decoded = JsUnpacker.unpack(html);
        if (decoded == null) {
            decoded = html;
        }
        String url = JsUnpacker.find(decoded, "wurl\\s*=\\s*\"([^\"]+)\"");
        if (url == null) {
            url = JsUnpacker.find(decoded, "wurl\\s*=\\s*'([^']+)'");
        }
        if (url == null) {
            url = JsUnpacker.find(html, "wurl\\s*=\\s*\"([^\"]+)\"");
        }
        if (url == null) {
            throw new IllegalStateException("Mixdrop file URL not found");
        }
        if (url.startsWith("//")) {
            url = "https:" + url;
        }

        final Map<String, String> streamHeaders = new LinkedHashMap<>();
        streamHeaders.put("Referer", Http.origin(embedFinal) + "/");
        streamHeaders.put("User-Agent", Http.CHROME_UA);
        return new ResolvedStream(Urls.https(url), qualityOf(html), "Mixdrop",
                streamHeaders);
    }

    // ------------------------------------------------------------------
    // Vidmoly / Voe / Filemoon / Streamtape / Uqload / Vidoza
    // ------------------------------------------------------------------

    private static ResolvedStream streamtape(final Downloader downloader, final String embedUrl)
            throws Exception {
        final Response response = Http.get(downloader, embedUrl, refererHeaders(embedUrl));
        final String html = response.responseBody();
        if (looksBlocked(html)) {
            throw new IllegalStateException("Streamtape is blocked");
        }
        final String embedFinal = Http.finalUrl(response, embedUrl);
        final String robot = find(html, "id=\"robotlink\"[^>]*>(.*?)</");
        String link = robot == null ? null : find(robot, "(//[^\"']*get_video[^\"']*)");
        if (link == null) {
            link = find(html, "(//[^\"']*get_video[^\"']*)");
        }
        if (link == null) {
            link = find(html, "(https?://[^\"'\\s<>]+get_video[^\"'\\s<>]*)");
        }
        if (link == null) {
            link = find(html, "(https?://[^\"'\\s<>]+\\.(?:mp4|m3u8)[^\"'\\s<>]*)");
        }
        if (link == null) {
            throw new IllegalStateException("Streamtape file URL not found");
        }
        link = link.replace("&amp;", "&");
        if (link.startsWith("//")) {
            link = "https:" + link;
        }
        if (link.contains("get_video") && !link.contains("stream=")) {
            link = link + "&stream=1";
        }
        return finish(link, html, "Streamtape", embedFinal);
    }

    private static ResolvedStream vidmoly(final Downloader downloader, final String embedUrl)
            throws Exception {
        final Response response = Http.get(downloader, embedUrl, refererHeaders(embedUrl));
        final String html = response.responseBody();
        if (looksBlocked(html)) {
            throw new IllegalStateException("Vidmoly is blocked");
        }
        final String embedFinal = Http.finalUrl(response, embedUrl);
        final String decoded = unpackOrHtml(html);
        String url = find(decoded, "sources\\s*:\\s*\\[\\s*\\{[^}]*file\\s*:\\s*[\"']([^\"']+)",
                "file\\s*:\\s*[\"']([^\"']+\\.(?:m3u8|mp4)[^\"']*)",
                "(https?://[^\"'\\s<>]+\\.m3u8[^\"'\\s<>]*)");
        if (url == null) {
            throw new IllegalStateException("Vidmoly file URL not found");
        }
        return finish(url, html, "Vidmoly", embedFinal);
    }

    private static ResolvedStream voe(final Downloader downloader, final String embedUrl)
            throws Exception {
        final Response response = Http.get(downloader, embedUrl, refererHeaders(embedUrl));
        final String html = response.responseBody();
        if (looksBlocked(html)) {
            throw new IllegalStateException("Voe is blocked");
        }
        final String embedFinal = Http.finalUrl(response, embedUrl);
        final String decoded = unpackOrHtml(html);
        String url = find(decoded,
                "\"contentUrl\"\\s*:\\s*\"([^\"]+)\"",
                "sources\\s*:\\s*\\[\\s*\\{[^}]*file\\s*:\\s*[\"']([^\"']+)",
                "file\\s*:\\s*[\"']([^\"']+\\.(?:m3u8|mp4)[^\"']*)",
                "(https?://[^\"'\\s<>]+\\.m3u8[^\"'\\s<>]*)");
        if (url == null) {
            throw new IllegalStateException("Voe file URL not found");
        }
        return finish(url, html, "Voe", embedFinal);
    }

    private static ResolvedStream filemoon(final Downloader downloader, final String embedUrl,
                                           final String server) throws Exception {
        final Response response = Http.get(downloader, embedUrl, refererHeaders(embedUrl));
        final String html = response.responseBody();
        if (looksBlocked(html)) {
            throw new IllegalStateException(server + " is blocked");
        }
        final String embedFinal = Http.finalUrl(response, embedUrl);
        final String decoded = unpackOrHtml(html);
        String url = find(decoded,
                "sources\\s*:\\s*\\[\\s*\\{[^}]*file\\s*:\\s*[\"']([^\"']+)",
                "file\\s*:\\s*[\"']([^\"']+\\.(?:m3u8|mp4)[^\"']*)",
                "(https?://[^\"'\\s<>]+\\.m3u8[^\"'\\s<>]*)");
        if (url == null) {
            throw new IllegalStateException(server + " file URL not found");
        }
        return finish(url, html, server, embedFinal);
    }

    private static ResolvedStream uqload(final Downloader downloader, final String embedUrl)
            throws Exception {
        final Response response = Http.get(downloader, embedUrl, refererHeaders(embedUrl));
        final String html = response.responseBody();
        if (looksBlocked(html)) {
            throw new IllegalStateException("Uqload is blocked");
        }
        final String embedFinal = Http.finalUrl(response, embedUrl);
        final String decoded = unpackOrHtml(html);
        String url = find(decoded,
                "sources\\s*:\\s*\\[\\s*(?:\\{[^}]*file\\s*:\\s*)?[\"']([^\"']+)",
                "video_url\\s*:\\s*[\"']([^\"']+)",
                "(https?://[^\"'\\s<>]+\\.(?:mp4|m3u8)[^\"'\\s<>]*)");
        if (url == null) {
            throw new IllegalStateException("Uqload file URL not found");
        }
        return finish(url, html, "Uqload", embedFinal);
    }

    private static ResolvedStream mp4upload(final Downloader downloader, final String embedUrl)
            throws Exception {
        final Response response = Http.get(downloader, embedUrl, refererHeaders(embedUrl));
        final String html = response.responseBody();
        if (looksBlocked(html)) {
            throw new IllegalStateException("MP4Upload is blocked");
        }
        final String embedFinal = Http.finalUrl(response, embedUrl);
        // The current player renders the direct file in a plain <video src="..."> tag.
        String url = find(html,
                "<video[^>]+src\\s*=\\s*[\"']([^\"']+)[\"']",
                "(https?://[^\"'\\s<>]+\\.(?:mp4|m3u8)[^\"'\\s<>]*)");
        if (url == null) {
            throw new IllegalStateException("MP4Upload file URL not found");
        }
        url = Html.decode(url);
        return finish(url, html, "MP4Upload", embedFinal);
    }

    private static ResolvedStream vidoza(final Downloader downloader, final String embedUrl)
            throws Exception {
        final Response response = Http.get(downloader, embedUrl, refererHeaders(embedUrl));
        final String html = response.responseBody();
        if (looksBlocked(html)) {
            throw new IllegalStateException("Vidoza is blocked");
        }
        final String embedFinal = Http.finalUrl(response, embedUrl);
        String url = find(html,
                "sourcesCode\\s*:\\s*\\[\\s*\\{[^}]*src\\s*:\\s*[\"']([^\"']+)",
                "src\\s*:\\s*[\"']([^\"']+\\.(?:mp4|m3u8)[^\"']*)");
        if (url == null) {
            throw new IllegalStateException("Vidoza file URL not found");
        }
        return finish(url, html, "Vidoza", embedFinal);
    }

    private static Map<String, String> refererHeaders(final String embedUrl) {
        final Map<String, String> headers = new LinkedHashMap<>();
        final String host = Urls.hostOf(embedUrl);
        if (host != null) {
            headers.put("Referer", "https://" + host + "/");
        }
        headers.put("User-Agent", Http.CHROME_UA);
        return headers;
    }

    private static ResolvedStream finish(final String rawUrl, final String qualitySource,
                                         final String server, final String embedFinal) {
        final String url = Urls.https(rawUrl);
        if (url == null) {
            return null;
        }
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Referer", Http.origin(embedFinal) + "/");
        headers.put("User-Agent", Http.CHROME_UA);
        return new ResolvedStream(url, qualityOf(qualitySource), server, headers);
    }

    private static String unpackOrHtml(final String html) {
        final String unpacked = JsUnpacker.unpack(html);
        return unpacked == null ? html : unpacked;
    }

    private static String find(final String value, final String... patterns) {
        if (value == null) {
            return null;
        }
        for (final String pattern : patterns) {
            final Matcher matcher = Pattern.compile(pattern,
                    Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(value);
            if (matcher.find()) {
                String found = matcher.group(1);
                if (found != null) {
                    found = found.trim().replace("\\/", "/");
                    if (!found.isEmpty()) {
                        return found;
                    }
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------

    private static boolean looksBlocked(final String html) {
        if (html == null) {
            return false;
        }
        final String lower = html.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("just a moment") || lower.contains("cf-challenge")
                || (lower.contains("challenge-platform") && lower.length() < 20000);
    }

    private static String qualityOf(final String html) {
        final Matcher matcher = TITLE.matcher(html);
        final String title = matcher.find() ? Text.clean(matcher.group(1)) : "";
        final String quality = Text.quality(title);
        return quality.isEmpty() ? "Auto" : quality;
    }

    /** Exposed for diagnostics: the hosts a provider knows how to resolve. */
    public static Set<String> hosts() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(java.util.Arrays.asList(
                "doodstream", "my3cloud", "playmogo", "luluvdo", "audinifer", "hgcloud",
                "mixdrop", "mxdrop", "1xdrop", "updown", "vidmoly", "voe", "filemoon",
                "byse", "vidara", "f75s", "streamtape", "uqload", "mp4upload", "vidoza",
                "1vid", "mp4plus", "anafast", "vidoba", "vidspeed", "vidtube",
                "okstream", "streamruby", "earnvids", "lulustream", "d0o0d",
                "fastvip", "vidhide", "callistanise", "streamhg", "minochinos",
                "morencius", "mycima-my")));
    }
}
