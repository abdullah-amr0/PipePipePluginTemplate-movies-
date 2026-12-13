package com.abdullah.movies.util;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal Dean Edwards packer unpacker, the format used by Mixdrop and a few other hosts.
 * It is intentionally small: the plugin only needs the unpacked {@code MDCore} block.
 */
public final class JsUnpacker {

    private static final Pattern CALL = Pattern.compile(
            "}\\s*\\(\\s*'((?:\\\\.|[^'\\\\])*)'\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,"
                    + "\\s*'((?:\\\\.|[^'\\\\])*)'\\s*\\.split\\('\\|'\\)",
            Pattern.DOTALL);
    private static final Pattern WORD = Pattern.compile("[0-9A-Za-z]+");

    private JsUnpacker() {
    }

    /** @return the unpacked script or {@code null} when the input is not packed. */
    public static String unpack(final String source) {
        if (source == null || !source.contains("eval(function(p,a,c,k,e,d)")) {
            return null;
        }
        final Matcher matcher = CALL.matcher(source);
        if (!matcher.find()) {
            return null;
        }

        final int radix;
        final String payload;
        final List<String> words;
        try {
            payload = unescape(matcher.group(1));
            radix = Integer.parseInt(matcher.group(2));
            final String dictionary = unescape(matcher.group(4));
            words = new ArrayList<>();
            int start = 0;
            for (int i = 0; i <= dictionary.length(); i++) {
                if (i == dictionary.length() || dictionary.charAt(i) == '|') {
                    words.add(dictionary.substring(start, i));
                    start = i + 1;
                }
            }
        } catch (final Exception e) {
            return null;
        }

        final StringBuffer out = new StringBuffer();
        final Matcher wordMatcher = WORD.matcher(payload);
        while (wordMatcher.find()) {
            final String token = wordMatcher.group();
            String replacement = token;
            try {
                final int index = Integer.parseInt(token, radix);
                if (index >= 0 && index < words.size() && !words.get(index).isEmpty()) {
                    replacement = words.get(index);
                }
            } catch (final NumberFormatException ignored) {
                // not a dictionary reference, keep the original token
            }
            wordMatcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        wordMatcher.appendTail(out);
        return out.toString();
    }

    public static String find(final String source, final String regex) {
        final Matcher matcher = Pattern.compile(regex, Pattern.DOTALL).matcher(source);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String unescape(final String value) {
        final StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            if (c != '\\' || i + 1 >= value.length()) {
                out.append(c);
                continue;
            }
            final char next = value.charAt(++i);
            switch (next) {
                case 'n':
                    out.append('\n');
                    break;
                case 'r':
                    out.append('\r');
                    break;
                case 't':
                    out.append('\t');
                    break;
                case '\\':
                    out.append('\\');
                    break;
                case '\'':
                    out.append('\'');
                    break;
                case '"':
                    out.append('"');
                    break;
                default:
                    out.append('\\').append(next);
                    break;
            }
        }
        return out.toString();
    }
}
