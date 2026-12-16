package com.abdullah.movies.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Tiny HTML helpers shared by the new WordPress based providers. */
public final class Html {

    private static final Pattern TAG = Pattern.compile("<[^>]+>", Pattern.DOTALL);
    private static final Pattern NUMERIC = Pattern.compile("&#(?:x([0-9a-fA-F]+)|(\\d+));");

    private Html() {
    }

    public static String text(final String raw) {
        if (raw == null) {
            return "";
        }
        String value = TAG.matcher(raw).replaceAll(" ");
        value = decode(value);
        return Text.clean(value);
    }

    public static String decode(final String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#039;", "'")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ")
                .replace("&ndash;", "-")
                .replace("&mdash;", "-")
                .replace("&hellip;", "...")
                .replace("&rsquo;", "'")
                .replace("&lsquo;", "'")
                .replace("&ldquo;", "\"")
                .replace("&rdquo;", "\"");
        final Matcher numeric = NUMERIC.matcher(value);
        final StringBuffer out = new StringBuffer();
        while (numeric.find()) {
            try {
                final int code = numeric.group(1) != null
                        ? Integer.parseInt(numeric.group(1), 16)
                        : Integer.parseInt(numeric.group(2));
                numeric.appendReplacement(out, Matcher.quoteReplacement(
                        code > 0 ? new String(Character.toChars(code)) : ""));
            } catch (final Exception e) {
                numeric.appendReplacement(out, Matcher.quoteReplacement(numeric.group()));
            }
        }
        numeric.appendTail(out);
        return out.toString();
    }

    public static String attr(final String attributes, final String name) {
        if (attributes == null || name == null) {
            return null;
        }
        final Matcher matcher = Pattern.compile(name + "\\s*=\\s*\"([^\"]*)\"",
                Pattern.CASE_INSENSITIVE).matcher(attributes);
        return matcher.find() ? decode(matcher.group(1)) : null;
    }

    public static String singleAttr(final String attributes, final String name) {
        if (attributes == null || name == null) {
            return null;
        }
        final Matcher matcher = Pattern.compile(name + "\\s*=\\s*'([^']*)'",
                Pattern.CASE_INSENSITIVE).matcher(attributes);
        return matcher.find() ? decode(matcher.group(1)) : null;
    }

    public static String first(final String source, final String regex) {
        if (source == null) {
            return null;
        }
        final Matcher matcher = Pattern.compile(regex,
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(source);
        return matcher.find() ? matcher.group(1) : null;
    }

    public static String absolute(final String base, final String raw) {
        if (raw == null) {
            return null;
        }
        String value = decode(raw).trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.startsWith("//")) {
            value = "https:" + value;
        }
        if (value.startsWith("http://") || value.startsWith("https://")) {
            return Urls.https(value);
        }
        if (value.startsWith("/")) {
            final String origin = Http.origin(base);
            return origin.isEmpty() ? null : Urls.https(origin + value);
        }
        try {
            return Urls.https(new java.net.URI(base).resolve(value).toString());
        } catch (final Exception e) {
            return null;
        }
    }

    public static String stripQuery(final String url) {
        if (url == null) {
            return null;
        }
        final int query = url.indexOf('?');
        return query < 0 ? url : url.substring(0, query);
    }
}
