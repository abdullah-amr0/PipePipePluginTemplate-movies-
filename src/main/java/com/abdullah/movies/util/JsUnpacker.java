package com.abdullah.movies.util;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal Dean Edwards packer unpacker, the format used by Mixdrop and by the 1vid /
 * MP4Plus / VidSpeed family.
 *
 * <p>The argument list is parsed by hand: the original regex used two
 * {@code (?:x|y)*} groups, which overflows the regex stack on the long packed payloads
 * these players ship.</p>
 */
public final class JsUnpacker {

    private static final String MARKER = "eval(function(p,a,c,k,e,d)";
    private static final Pattern WORD = Pattern.compile("[0-9A-Za-z]+");

    private JsUnpacker() {
    }

    /** @return the unpacked script or {@code null} when the input is not packed. */
    public static String unpack(final String source) {
        if (source == null) {
            return null;
        }
        final int marker = source.indexOf(MARKER);
        if (marker < 0) {
            return null;
        }
        int i = source.indexOf("}(", marker);
        if (i < 0) {
            return null;
        }
        i += 2;
        try {
            i = skipSpace(source, i);
            final StringBuilder payloadBuilder = new StringBuilder();
            i = readQuoted(source, i, payloadBuilder);
            final String payload = payloadBuilder.toString();

            i = skipSpace(source, i);
            if (i >= source.length() || source.charAt(i) != ',') {
                return null;
            }
            i = skipSpace(source, i + 1);
            final int numberEnd = numberEnd(source, i);
            if (numberEnd == i) {
                return null;
            }
            final int radix = Integer.parseInt(source.substring(i, numberEnd));
            i = numberEnd;

            i = skipSpace(source, i);
            if (i >= source.length() || source.charAt(i) != ',') {
                return null;
            }
            i = skipSpace(source, i + 1);
            final int countEnd = numberEnd(source, i);
            if (countEnd == i) {
                return null;
            }
            i = countEnd;

            i = skipSpace(source, i);
            if (i >= source.length() || source.charAt(i) != ',') {
                return null;
            }
            i = skipSpace(source, i + 1);
            final StringBuilder dictionaryBuilder = new StringBuilder();
            readQuoted(source, i, dictionaryBuilder);

            final List<String> words = new ArrayList<>();
            final String dictionary = dictionaryBuilder.toString();
            int start = 0;
            for (int p = 0; p <= dictionary.length(); p++) {
                if (p == dictionary.length() || dictionary.charAt(p) == '|') {
                    words.add(dictionary.substring(start, p));
                    start = p + 1;
                }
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
        } catch (final Exception e) {
            return null;
        }
    }

    public static String find(final String source, final String regex) {
        final Matcher matcher = Pattern.compile(regex, Pattern.DOTALL).matcher(source);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static int skipSpace(final String source, final int from) {
        int i = from;
        while (i < source.length() && Character.isWhitespace(source.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int numberEnd(final String source, final int from) {
        int i = from;
        while (i < source.length() && source.charAt(i) >= '0' && source.charAt(i) <= '9') {
            i++;
        }
        return i;
    }

    /** Reads a single quoted JavaScript string starting at {@code from}. */
    private static int readQuoted(final String source, final int from,
                                  final StringBuilder out) {
        int i = from;
        if (i >= source.length()) {
            throw new IllegalArgumentException("unexpected end");
        }
        final char quote = source.charAt(i);
        if (quote != '\'' && quote != '"') {
            throw new IllegalArgumentException("expected quote");
        }
        i++;
        while (i < source.length()) {
            final char c = source.charAt(i++);
            if (c == '\\' && i < source.length()) {
                final char next = source.charAt(i++);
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
                    case 'b':
                        out.append('\b');
                        break;
                    case 'f':
                        out.append('\f');
                        break;
                    case 'v':
                        out.append('\u000B');
                        break;
                    default:
                        out.append(next);
                        break;
                }
                continue;
            }
            if (c == quote) {
                return i;
            }
            out.append(c);
        }
        throw new IllegalArgumentException("unterminated string");
    }
}
