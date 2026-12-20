package com.abdullah.movies.util;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Title normalisation and edition (dubbing / subtitling) helpers shared by the unified
 * search results and the playback track builder.
 */
public final class Titles {

    private static final String DUB_QUALIFIERS =
            "(?:مصري(?:ة)?|خليجي(?:ة)?|سوري(?:ة)?|لبناني(?:ة)?|تركي(?:ة)?|هندي(?:ة)?"
                    + "|عراقي(?:ة)?|مغربي(?:ة)?|جزائري(?:ة)?|تونسي(?:ة)?|يمني(?:ة)?"
                    + "|سعودي(?:ة)?|كويتي(?:ة)?|اماراتي(?:ة)?|إماراتي(?:ة)?|قطري(?:ة)?"
                    + "|بحريني(?:ة)?|عماني(?:ة)?|اردني(?:ة)?|أردني(?:ة)?|فلسطيني(?:ة)?"
                    + "|سوداني(?:ة)?|ليبي(?:ة)?|موريتاني(?:ة)?|عربي(?:ة)?|اوروبي(?:ة)?"
                    + "|أوروبي(?:ة)?|انجليزي(?:ة)?|إنجليزي(?:ة)?|فرنسي(?:ة)?|ألماني(?:ة)?"
                    + "|الماني(?:ة)?|اسباني(?:ة)?|إسباني(?:ة)?|ايطالي(?:ة)?|إيطالي(?:ة)?"
                    + "|ياباني(?:ة)?|كوري(?:ة)?|صيني(?:ة)?|روسي(?:ة)?|لاتيني(?:ة)?"
                    + "|بالعربية|بالعربي|بالإنجليزية|بالانجليزية"
                    + "|egyptian|gulf|syrian|lebanese|turkish|indian|iraqi|moroccan|arabic)";

    private static final Pattern DUB_MARKER = Pattern.compile(
            "(?i)(?:مدبلج(?:ة|ه)?|دبلجة|(?<![A-Za-z])dubbed(?![A-Za-z]))"
                    + "(?:\\s*[:\\-]?\\s*" + DUB_QUALIFIERS + ")?");
    private static final Pattern SUB_MARKER = Pattern.compile(
            "(?i)مترجم(?:ة|ه)?|subtitled|subbed");
    private static final Pattern LEADING_NOISE = Pattern.compile(
            "^\\s*(?:مشاهدة|مشاهده|تحميل|تنزيل|أون\\s*لاين|اون\\s*لاين)\\s+");
    private static final Pattern LEADING_KIND = Pattern.compile(
            "^\\s*(?:فيلم|مسلسل|انمي|أنمي|برنامج|مسرحية|كرتون)\\s+");
    private static final Pattern SEASON_CUT = Pattern.compile(
            "\\s+(?:الموسم|Season|S\\d{1,2})(?=[\\s:._-]|$).*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern EPISODE_CUT = Pattern.compile(
            "\\s+(?:الحلقة|Episode)\\s*\\d*.*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern QUALITY_WORDS = Pattern.compile(
            "(?i)\\b(?:2160p?|1440p?|1080p?|720p?|480p?|360p?|240p?|4K|UHD|FHD|HD|"
                    + "WEB[- ]?DL|WEBRip|BluRay|BRRip|HDRip|HDTV|x264|x265)\\b");
    private static final Pattern SITE_SUFFIX = Pattern.compile(
            "\\s*[|\\-–]\\s*(?:توك توك سينما|سيما فور يو|اكوام|أكوام|Akwam|Movizland"
                    + "|موفيز لاند|فشار فيديو|Top Cinema|توب سينما|Wecima|MySeed|CimaClub"
                    + "|Aflaam|5TV).*$", Pattern.CASE_INSENSITIVE);
    // Android's ICU-backed regex engine rejects the inline UNICODE_CHARACTER_CLASS flag
    // (?U) (and its \b is not suitable for Arabic), so use explicit letter/digit
    // lookarounds around the Arabic noise words instead.
    private static final Pattern ARABIC_NOISE = Pattern.compile(
            "(?<![\\p{L}\\p{N}])(?:مترجم(?:ة|ه)?|مدبلج(?:ة|ه)?|كامل(?:ة|ه)?"
                    + "|اون\\s*لاين|أون\\s*لاين)(?![\\p{L}\\p{N}])");
    private static final Pattern YEAR_PAREN = Pattern.compile(
            "\\s*[\\(\\[]\\s*(?:19|20)\\d{2}\\s*[\\)\\]]\\s*$");
    private static final Pattern YEAR_ANY = Pattern.compile("\\b(19\\d{2}|20[0-2]\\d)\\b");
    private static final Pattern YEAR_TRAILING = Pattern.compile(
            "\\s*[\\-–:]?\\s*(?:19|20)\\d{2}\\s*$");
    private static final Pattern PARENS = Pattern.compile("\\s*\\([^)]*\\)\\s*$");

    private Titles() {
    }

    /** Human readable edition marker, e.g. "مدبلج مصري" or "مترجم". */
    public static String edition(final String raw) {
        if (raw == null) {
            return "";
        }
        final Matcher dub = DUB_MARKER.matcher(raw);
        if (dub.find()) {
            final String matched = Text.clean(dub.group());
            final Matcher q = Pattern.compile("(?i)" + DUB_QUALIFIERS).matcher(matched);
            if (q.find()) {
                return "مدبلج " + q.group();
            }
            return "مدبلج";
        }
        if (SUB_MARKER.matcher(raw).find() || raw.contains("مترجم")) {
            return "مترجم";
        }
        return "";
    }

    /** Removes dubbing/subtitling markers and their qualifier from a title. */
    public static String stripFlavor(final String raw) {
        if (raw == null) {
            return "";
        }
        String value = DUB_MARKER.matcher(raw).replaceAll(" ");
        value = SUB_MARKER.matcher(value).replaceAll(" ");
        return Text.clean(value);
    }

    /** Clean title without prefixes, site names, quality noise or edition markers. */
    public static String displayTitle(final String raw) {
        if (raw == null) {
            return "";
        }
        String value = Html.text(raw);
        value = SITE_SUFFIX.matcher(value).replaceAll("");
        // Remove leading site/kind noise a few times ("مشاهدة فيلم ...").
        for (int i = 0; i < 4; i++) {
            final String before = value;
            value = LEADING_NOISE.matcher(value).replaceFirst("");
            value = LEADING_KIND.matcher(value).replaceFirst("");
            value = LEADING_NOISE.matcher(value).replaceFirst("");
            if (before.equals(value)) {
                break;
            }
        }
        value = SEASON_CUT.matcher(value).replaceAll("");
        value = EPISODE_CUT.matcher(value).replaceAll("");
        value = stripFlavor(value);
        value = QUALITY_WORDS.matcher(value).replaceAll(" ");
        value = ARABIC_NOISE.matcher(value).replaceAll(" ");
        value = YEAR_PAREN.matcher(value).replaceAll("");
        value = YEAR_TRAILING.matcher(value).replaceAll("");
        // Drop a trailing descriptive parenthetical such as "(2024)" leftovers.
        value = PARENS.matcher(value).replaceAll("");
        value = Text.clean(value);
        value = value.replaceAll("^[\\s:\\-–,،]+", "").replaceAll("[\\s:\\-–,،]+$", "");
        return value.isEmpty() ? Text.clean(Html.text(raw)) : value;
    }

    /** Normalised comparison key: Arabic letters unified, punctuation and case ignored. */
    public static String key(final String raw) {
        String value = displayTitle(raw).toLowerCase(Locale.ROOT);
        value = normalizeArabic(value);
        value = value.replace('&', ' ').replaceAll("\\bthe\\b", " ")
                .replaceAll("\\band\\b", " ");
        value = value.replaceAll("[^\\p{L}\\p{N}]+", "");
        final String withoutYear = value.replaceFirst("(?:19|20)\\d{2}$", "");
        if (!withoutYear.isEmpty()) {
            value = withoutYear;
        }
        return value;
    }

    public static boolean sameTitle(final String a, final String b) {
        final String left = key(a);
        final String right = key(b);
        return !left.isEmpty() && left.equals(right);
    }

    public static String year(final String raw) {
        if (raw == null) {
            return null;
        }
        final Matcher matcher = YEAR_ANY.matcher(raw);
        String found = null;
        while (matcher.find()) {
            found = matcher.group(1);
        }
        return found;
    }

    private static String normalizeArabic(final String value) {
        return value.replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
                .replace('ى', 'ي').replace('ة', 'ه').replace('ؤ', 'و').replace('ئ', 'ي')
                .replaceAll("[\\u064B-\\u065F\\u0670\\u0640]", "");
    }
}
