package com.cubby.explox.domain;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Masks swearing and slurs, and hides {@link ContactDetails}. A safety net, not a guarantee. */
public final class ChatFilter {
    private static final List<String> STEMS = List.of("fuck", "shit", "bitch", "asshole", "cunt", "dick", "pussy",
            "whore", "slut", "bastard", "nigg", "nigger", "nigga", "fag", "fagg", "faggot", "retard", "rape", "rapist",
            "nazi", "porn", "sex", "nude", "nudes", "kys", "cock", "penis", "vagina", "boob", "tits");
    private static final Map<Character, Character> LEET = Map.ofEntries(Map.entry('@', 'a'), Map.entry('4', 'a'),
            Map.entry('0', 'o'), Map.entry('1', 'i'), Map.entry('!', 'i'), Map.entry('3', 'e'), Map.entry('$', 's'),
            Map.entry('5', 's'), Map.entry('7', 't'), Map.entry('+', 't'), Map.entry('8', 'b'));
    private static final String WS = ContactDetails.WS;

    private static final Pattern TOKEN = Pattern.compile("[^" + WS + "]+");
    // Bounded repeat: an unbounded group overflows the stack in Java's regex engine.
    private static final Pattern SPACED = Pattern.compile("(?i)\\b(?:[a-z][" + WS + ".\\-_*]++){2,40}[a-z]\\b");
    private static final Pattern SEPARATORS = Pattern.compile("[" + WS + ".\\-_*]");

    public String clean(String text) {
        String t = ContactDetails.hide(text == null ? "" : text);
        t = TOKEN.matcher(t).replaceAll(m -> isBad(m.group()) ? mask(m.group()) : quote(m.group()));
        return SPACED.matcher(t).replaceAll(m ->
                isBad(SEPARATORS.matcher(m.group()).replaceAll("")) ? mask(m.group()) : quote(m.group()));
    }

    public boolean isClean(String text) {
        return clean(text).equals(text);
    }

    private static String quote(String s) {
        return java.util.regex.Matcher.quoteReplacement(s);
    }

    private static String mask(String s) {
        return TOKEN.matcher(s).replaceAll(m -> "*".repeat(m.group().length()));
    }

    private static boolean isBad(String token) {
        String plain = plain(token);
        if (plain.length() < 3) return false;
        String single = plain.replaceAll("(.)\\1+", "$1");
        // A stem with a double letter must match the doubled form, or "boob" would also hide "Bob".
        return STEMS.stream().anyMatch(s -> matches(plain, s) || (!s.matches(".*(.)\\1.*") && matches(single, s)));
    }

    private static boolean matches(String word, String stem) {
        if (stem.length() > 4) return word.contains(stem);
        return word.equals(stem) || word.equals(stem + "s") || word.equals(stem + "ing") || word.equals(stem + "ed")
                || word.equals(stem + "er") || word.equals(stem + "y");
    }

    private static String plain(String s) {
        StringBuilder o = new StringBuilder();
        for (char c : s.toLowerCase(java.util.Locale.ROOT).toCharArray()) {
            char m = LEET.getOrDefault(c, c);
            if (m >= 'a' && m <= 'z') o.append(m);
        }
        return o.toString().replaceAll("(.)\\1{2,}", "$1$1");
    }
}
