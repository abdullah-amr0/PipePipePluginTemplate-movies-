package com.abdullah.movies.util;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;

import org.schabi.newpipe.extractor.downloader.Downloader;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * WordPress REST helpers shared by the new Arabic providers.
 *
 * <p>All six sites are ordinary WordPress installations, so a title search can use
 * {@code /wp-json/wp/v2/posts?search=...}. The API is deliberately fuzzy: "the rookie"
 * also returns "Boston Blue", so every result is checked against the query tokens before it
 * reaches the UI.</p>
 */
public final class Wp {

    private static final Pattern TITLE_TAG = Pattern.compile(
            "<title[^>]*>(.*?)</title>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern H1 = Pattern.compile(
            "<h1[^>]*>(.*?)</h1>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern OG_IMAGE = Pattern.compile(
            "<meta[^>]*property=\"og:image\"[^>]*content=\"([^\"]+)\"",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern META_DESCRIPTION = Pattern.compile(
            "<meta[^>]*name=\"description\"[^>]*content=\"([^\"]*)\"",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern YEAR = Pattern.compile("\\b(19\\d{2}|20\\d{2})\\b");
    private static final Pattern IS_EPISODE = Pattern.compile(
            "(?i)الحلقة\\s*\\S+|\\bS\\d{1,2}\\s*E\\d{1,3}\\b|\\bseason\\s*\\d+\\b");
    private static final Pattern DUBBED = Pattern.compile("مدبلج|دبلجة|dubbed", Pattern.CASE_INSENSITIVE);
    private static final String DUB_QUALIFIERS =
            "(?:مصري(?:ة)?|خليجي(?:ة)?|سوري(?:ة)?|لبناني(?:ة)?|تركي(?:ة)?|هندي(?:ة)?"
                    + "|عراقي(?:ة)?|مغربي(?:ة)?|جزائري(?:ة)?|تونسي(?:ة)?|يمني(?:ة)?"
                    + "|سعودي(?:ة)?|كويتي(?:ة)?|اماراتي(?:ة)?|إماراتي(?:ة)?|قطري(?:ة)?"
                    + "|بحريني(?:ة)?|عماني(?:ة)?|اردني(?:ة)?|أردني(?:ة)?|فلسطيني(?:ة)?"
                    + "|سوداني(?:ة)?|ليبي(?:ة)?|موريتاني(?:ة)?|عربي(?:ة)?|اوروبي(?:ة)?"
                    + "|أوروبي(?:ة)?|انجليزي(?:ة)?|إنجليزي(?:ة)?|فرنسي(?:ة)?|ألماني(?:ة)?"
                    + "|الماني(?:ة)?|اسباني(?:ة)?|إسباني(?:ة)?|ايطالي(?:ة)?|إيطالي(?:ة)?"
                    + "|ياباني(?:ة)?|كوري(?:ة)?|صيني(?:ة)?|روسي(?:ة)?|لاتيني(?:ة)?"
                    + "|egyptian|gulf|syrian|lebanese|turkish|indian|iraqi|moroccan|arabic)";
    private static final Pattern DUB_PHRASE = Pattern.compile(
            "(?i)(?:مدبلج(?:ة|ه)?|دبلجة|(?<![A-Za-z])dubbed(?![A-Za-z]))"
                    + "(?:\\s*[:\\-]?\\s*" + DUB_QUALIFIERS + ")?");
    private static final Pattern DUB_QUALIFIER = Pattern.compile(
            "(?i)(?:مدبلج(?:ة|ه)?|دبلجة|(?<![A-Za-z])dubbed(?![A-Za-z]))"
                    + "\\s*[:\\-]?\\s*(" + DUB_QUALIFIERS + ")");
    private static final Pattern TRAILING_NOISE = Pattern.compile(
            "(?i)\\s*(?:مترجم(?:ة)?|مدبلج(?:ة)?|كامل(?:ة)?|اون\\s*لاين|أون\\s*لاين|HD|WEB[- ]?DL|1080p|720p|480p)\\s*$");
    // Java's \b only knows ASCII word characters, so Arabic markers must use an explicit
    // whitespace/end lookahead instead of a word boundary.
    private static final Pattern SEASON_CUT = Pattern.compile(
            "\\s+(?:الموسم|Season|S\\d{1,2})(?=[\\s:.-]|$).*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern EPISODE_CUT = Pattern.compile(
            "\\s+(?:الحلقة|Episode)(?=[\\s:.-]|$).*$", Pattern.CASE_INSENSITIVE);
    private static final Set<String> STOP = new LinkedHashSet<>();

    static {
        STOP.add("فيلم");
        STOP.add("مسلسل");
        STOP.add("انمي");
        STOP.add("أنمي");
        STOP.add("مشاهدة");
        STOP.add("مشاهده");
        STOP.add("تحميل");
        STOP.add("مترجم");
        STOP.add("مترجمة");
        STOP.add("مدبلج");
        STOP.add("مدبلجة");
        STOP.add("اون");
        STOP.add("لاين");
        STOP.add("أون");
        STOP.add("كامل");
        STOP.add("الحلقة");
        STOP.add("الموسم");
        STOP.add("the");
        STOP.add("and");
        STOP.add("of");
        STOP.add("a");
        STOP.add("an");
        STOP.add("part");
    }

    private Wp() {
    }

    /** A WordPress post as needed by the providers. */
    public static final class Post {
        public final int id;
        public final String title;
        public final String link;
        public final String poster;

        Post(final int id, final String title, final String link, final String poster) {
            this.id = id;
            this.title = title;
            this.link = link;
            this.poster = poster;
        }
    }

    public static Map<String, String> headers(final String referer) {
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept-Language", "ar,en;q=0.8");
        if (referer != null && !referer.isEmpty()) {
            headers.put("Referer", referer);
        }
        return headers;
    }

    /** Searches one page of posts; a failure only loses this page. */
    public static List<Post> search(final Downloader downloader, final String base,
                                    final String query, final int perPage) throws Exception {
        return searchPage(downloader, base, query, 1, perPage);
    }

    public static List<Post> searchPage(final Downloader downloader, final String base,
                                        final String query, final int page,
                                        final int perPage) throws Exception {
        final String url = base + "/wp-json/wp/v2/posts?search=" + Urls.encode(query)
                // Embedding only the featured media is several times faster than a full
                // _embed (which also serializes terms, authors and replies) while still
                // giving every result its poster.
                + "&per_page=" + perPage + "&page=" + page + "&_embed=wp:featuredmedia";
        final String body = Http.body(downloader, url, headers(base + "/"));
        return parsePosts(body);
    }

    /** Up to {@code pages} result pages, stopping as soon as the API returns a short page. */
    public static List<Post> searchAll(final Downloader downloader, final String base,
                                       final String query, final int perPage,
                                       final int pages) {
        final List<Post> posts = new ArrayList<>();
        for (int page = 1; page <= pages; page++) {
            try {
                final List<Post> current = searchPage(downloader, base, query, page, perPage);
                posts.addAll(current);
                if (current.size() < perPage) {
                    break;
                }
            } catch (final Exception ignored) {
                break;
            }
        }
        return posts;
    }

    public static List<Post> parsePosts(final String body) throws Exception {
        final List<Post> posts = new ArrayList<>();
        final JsonArray array;
        try {
            array = JsonParser.array().from(body);
        } catch (final Exception e) {
            return posts;
        }
        for (int i = 0; i < array.size(); i++) {
            final Object raw = array.get(i);
            if (!(raw instanceof JsonObject)) {
                continue;
            }
            final JsonObject post = (JsonObject) raw;
            final String link = Urls.https(post.getString("link", ""));
            final String title = Html.text(post.getObject("title", new JsonObject())
                    .getString("rendered", ""));
            if (link == null || title.isEmpty()) {
                continue;
            }
            String poster = null;
            try {
                final JsonObject embedded = post.getObject("_embedded");
                final JsonArray media = embedded == null ? null
                        : embedded.getArray("wp:featuredmedia");
                if (media != null && media.size() > 0) {
                    final Object first = media.get(0);
                    if (first instanceof JsonObject) {
                        poster = Urls.https(((JsonObject) first).getString("source_url", ""));
                    }
                }
            } catch (final Exception ignored) {
                // the poster is optional
            }
            posts.add(new Post(post.getInt("id", 0), title, link, poster));
        }
        return posts;
    }

    public static boolean isEpisode(final String title) {
        return title != null && IS_EPISODE.matcher(title).find();
    }

    public static boolean isSeries(final String title) {
        if (title == null) {
            return false;
        }
        if (title.contains("فيلم")) {
            return false;
        }
        final String lower = title.toLowerCase(Locale.ROOT);
        return title.contains("مسلسل") || title.contains("انمي") || title.contains("أنمي")
                || lower.contains("series") || lower.contains("anime")
                || (isEpisode(title) && title.contains("الموسم"));
    }

    public static boolean dubbed(final String title) {
        return title != null && DUBBED.matcher(title).find();
    }

    /**
     * Removes the dubbed/subtitled marker (and its language qualifier, e.g. "مدبلج مصري")
     * from a title. Used for grouping keys and show matching, not for display.
     */
    public static String stripFlavor(final String raw) {
        if (raw == null) {
            return "";
        }
        return DUB_PHRASE.matcher(raw).replaceAll(" ").replaceAll("\\s+", " ").trim();
    }

    /**
     * A key that keeps different dubbing editions apart: "مدبلج" and "مدبلج مصري", or
     * "مدبلج خليجي", are separate releases and must not collapse into one search result.
     */
    public static String flavorKey(final String title) {
        if (title == null || !dubbed(title)) {
            return "";
        }
        final Matcher matcher = DUB_QUALIFIER.matcher(title);
        if (matcher.find() && matcher.group(1) != null && !matcher.group(1).isEmpty()) {
            return "|dub-" + normalize(matcher.group(1)).replaceAll("\\s+", "");
        }
        return "|dub";
    }

    public static String titleTag(final String html) {
        final Matcher matcher = TITLE_TAG.matcher(html == null ? "" : html);
        return matcher.find() ? Html.text(matcher.group(1)) : "";
    }

    public static String h1(final String html) {
        final Matcher matcher = H1.matcher(html == null ? "" : html);
        return matcher.find() ? Html.text(matcher.group(1)) : "";
    }

    public static String ogImage(final String html) {
        final Matcher matcher = OG_IMAGE.matcher(html == null ? "" : html);
        return matcher.find() ? Urls.https(Html.decode(matcher.group(1))) : null;
    }

    public static String description(final String html) {
        final Matcher matcher = META_DESCRIPTION.matcher(html == null ? "" : html);
        return matcher.find() ? Html.text(matcher.group(1)) : "";
    }

    public static String year(final String title) {
        final Matcher matcher = YEAR.matcher(title == null ? "" : title);
        return matcher.find() ? matcher.group(1) : null;
    }

    /** Clean title of a movie post, preserving the dubbed marker. */
    public static String movieTitle(final String raw) {
        String title = cleanTitle(raw);
        title = title.replaceFirst("^(?:مشاهدة|مشاهده|تحميل)\\s+", "");
        title = title.replaceFirst("^(?:فيلم|مسلسل)\\s+", "");
        title = TRAILING_NOISE.matcher(title).replaceAll("");
        title = Html.text(title);
        final boolean dubbed = dubbed(raw);
        if (dubbed && !title.contains("مدبلج")) {
            title = title + " مدبلج";
        }
        return title;
    }

    /** Series name without season/episode markers and site prefixes. */
    public static String showTitle(final String raw) {
        String title = cleanTitle(raw);
        title = title.replaceFirst("^(?:مشاهدة|مشاهده|تحميل)\\s+", "");
        title = title.replaceFirst("^(?:مسلسل|انمي|أنمي)\\s+", "");
        title = SEASON_CUT.matcher(title).replaceAll("");
        title = EPISODE_CUT.matcher(title).replaceAll("");
        title = TRAILING_NOISE.matcher(title).replaceAll("");
        title = title.replaceFirst("\\s*[-–]\\s*$", "");
        return Html.text(title);
    }

    private static String cleanTitle(final String raw) {
        return Html.text(raw == null ? "" : raw)
                .replaceFirst("\\s*[|\\-–]\\s*(?:توك توك سينما|سيما فور يو|اكوام|Akwam|Movizland|موفيز لاند|فشار فيديو|Top Cinema|توب سينما).*$", "")
                .trim();
    }

    public static boolean matches(final String query, final String title) {
        if (title == null) {
            return false;
        }
        final String q = normalize(query);
        final String t = normalize(title);
        if (q.isEmpty()) {
            return true;
        }
        if (t.contains(q)) {
            return true;
        }
        boolean meaningful = false;
        for (final String token : tokens(q)) {
            if (token.length() < 2 || STOP.contains(token)) {
                continue;
            }
            if (t.contains(token)) {
                if (token.length() >= 3 || token.matches("\\d+")) {
                    meaningful = true;
                }
            }
        }
        return meaningful;
    }

    /**
     * True when two titles name the same show. Comparing exact token sets keeps
     * "Spider-Noir" and "Spider-Noir Colour" as two separate series.
     */
    public static boolean sameShow(final String a, final String b) {
        final String left = showKey(a);
        final String right = showKey(b);
        if (left.isEmpty() || right.isEmpty()) {
            return false;
        }
        if (left.equals(right)) {
            return true;
        }
        return showTokens(a).equals(showTokens(b));
    }

    private static Set<String> showTokens(final String value) {
        final Set<String> out = new LinkedHashSet<>();
        for (final String token : normalize(stripFlavor(showTitle(value)))
                .split("[^\\p{L}\\p{N}]+")) {
            if (token.isEmpty() || "the".equals(token) || "a".equals(token)
                    || "an".equals(token) || "and".equals(token) || "of".equals(token)) {
                continue;
            }
            out.add(token);
        }
        return out;
    }

    public static String showKey(final String value) {
        return normalize(stripFlavor(showTitle(value))).replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    private static String normalize(final String value) {
        String text = Html.decode(value == null ? "" : value).toLowerCase(Locale.ROOT);
        text = text.replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
                .replace('ى', 'ي').replace('ة', 'ه');
        return Text.clean(text);
    }

    private static List<String> tokens(final String value) {
        final List<String> tokens = new ArrayList<>();
        for (final String token : value.split("[^\\p{L}\\p{N}]+")) {
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    /** Appends {@code /watch/} exactly once, the convention of five Arabic sites. */
    public static String watchUrl(final String pageUrl) {
        if (pageUrl == null) {
            return null;
        }
        String url = pageUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url + "/watch/";
    }

    public static String absolute(final String base, final String raw) {
        return Html.absolute(base, raw);
    }
}
