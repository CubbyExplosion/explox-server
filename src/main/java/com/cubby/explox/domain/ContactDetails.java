package com.cubby.explox.domain;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hides what would let a stranger find somebody outside the game: phone numbers, e-mail and web addresses, accounts
 * elsewhere and street addresses, also when they are spelled out. A safety net, not a guarantee.
 */
final class ContactDetails {
    private static final String HIDDEN = "[hidden]";
    private static final String LINK = "[link hidden]";
    /** What JavaScript's \s matched. */
    static final String WS = "\\t\\n\\x0B\\f\\r \\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff";

    /** Endings that are hardly ever the word after a full stop, so they also count when the dot is spelled out. */
    private static final String SURE_ENDING = "com|net|org|io|gg|tv|co|xyz|uk|de";
    private static final String ENDING = SURE_ENDING + "|me|app|ly|to|us|fr|es|nl|pl|ru|cn|au|ca|nz|info|biz|online"
            + "|site|dev|club|shop|store|link|live|edu|gov|cc|gl|chat|page|website|space|games?";
    private static final String AT = "[" + WS + "]?(?:[(\\[{<][" + WS + "]?at[" + WS + "]?[)\\]}>]|[" + WS + "]at[" + WS + "]|@)[" + WS + "]?";
    private static final String DOT = "[" + WS + "]?(?:[(\\[{<][" + WS + "]?(?:dot|\\.)[" + WS + "]?[)\\]}>]|[" + WS + "]dot[" + WS
            + "]|[" + WS + "]\\.)[" + WS + "]?";

    // The look-behinds make each run be tried once, so long input cannot stall the server.
    private static final Pattern EMAIL = Pattern.compile("(?<![\\w.+-])[\\w.+-]++@[\\w-]++\\.[\\w.-]+");
    private static final Pattern SPELLED_EMAIL = Pattern.compile("(?i)(?<![\\w.+-])[\\w.+-]{1,64}+" + AT
            + "[\\w-]{1,64}+(?:" + DOT + "|\\.)(?:" + SURE_ENDING + ")\\b");
    private static final Pattern URL = Pattern.compile("(?i)([a-z]{2,10}://|www\\.)[^" + WS + "]+");
    private static final Pattern DOMAIN = Pattern.compile("(?i)\\b[\\w-]+\\.(" + ENDING + ")\\b[^" + WS + "]*");
    private static final Pattern SPELLED_DOMAIN = Pattern.compile("(?i)(?<![\\w-])[\\w-]{1,64}+" + DOT + "(?:" + SURE_ENDING
            + ")\\b(?:/[^" + WS + "]*)?");
    private static final Pattern PHONE = Pattern.compile("\\+?\\p{Nd}[\\p{Nd}" + WS + "().-]{6,}\\p{Nd}");
    // Bounded repeats: unbounded groups overflow the stack in Java's regex engine.
    private static final Pattern SPREAD_NUMBER = Pattern.compile("\\p{Nd}(?:[^\\p{L}\\p{Nd}]{0,3}+\\p{Nd}){8,60}");
    private static final Pattern GROUPED_NUMBER = Pattern.compile("\\p{Nd}{1,3}(?:([,'])\\p{Nd}{3})(?:\\1\\p{Nd}{3})*");
    private static final String DIGIT = "(?:zero|oh|one|two|three|four|five|six|seven|eight|nine|double|triple|\\p{Nd})";
    private static final Pattern SPELLED_NUMBER = Pattern.compile("(?i)(?<![\\p{L}\\p{Nd}])" + DIGIT
            + "(?:[^\\p{L}\\p{Nd}]{0,3}+" + DIGIT + "){6,60}(?!\\p{L})");
    private static final Pattern LETTER = Pattern.compile("\\p{L}");
    /** Talking there instead of here is the first thing a stranger asks for, so the name of the place goes as well. */
    private static final Pattern ELSEWHERE = Pattern.compile("(?i)\\b(?:discord|snap[ -]?chat|insta(?:gram)?|whats[ -]?app|telegram"
            + "|tik[ -]?tok|skype|face[ -]?time|wechat)\\b(?:(?:[" + WS + "]{0,2}(?:\\b(?:is|name|id|user(?:name)?|tag|handle)\\b|[:=])){1,3}["
            + WS + "]{0,2}@?[\\w.#-]{1,40}|[" + WS + "]{1,2}@?(?=[\\w.#-]{0,39}[\\p{Nd}_#@])[\\w.#-]{1,40})?");
    private static final Pattern TAG = Pattern.compile("(?<![\\w.])[\\w.]{2,32}+#\\d{4}\\b");
    private static final Pattern STREET = Pattern.compile("(?i)\\b\\d{1,5}[a-d]?[" + WS + "]{1,2}(?:(?!(?:on|in|the|of|at|a|by|to|from|and)\\b)"
            + "[\\p{L}'-]{1,30}+[" + WS + "]{1,2}){1,2}(?:street|road|rd|avenue|ave|lane|boulevard|blvd|crescent)\\b");

    /** Marks that cannot be seen. Between letters or digits they only serve to get past a filter. */
    private static final Pattern UNSEEN = Pattern.compile("(?<=[\\p{L}\\p{Nd}@.])[\\p{Cf}&&[^\\ufeff]]+(?=[\\p{L}\\p{Nd}@.])");

    private ContactDetails() {}

    static String hide(String text) {
        String t = plainForms(UNSEEN.matcher(text).replaceAll(""));
        t = EMAIL.matcher(t).replaceAll(HIDDEN);
        t = SPELLED_EMAIL.matcher(t).replaceAll(HIDDEN);
        t = URL.matcher(t).replaceAll(LINK);
        t = DOMAIN.matcher(t).replaceAll(LINK);
        t = SPELLED_DOMAIN.matcher(t).replaceAll(LINK);
        t = PHONE.matcher(t).replaceAll(HIDDEN);
        t = SPREAD_NUMBER.matcher(t).replaceAll(m -> kept(m.group(), GROUPED_NUMBER.matcher(m.group()).matches()));
        // Seven digits written as digits are more often a price than a phone number.
        t = SPELLED_NUMBER.matcher(t).replaceAll(m -> kept(m.group(), !LETTER.matcher(m.group()).find()));
        t = ELSEWHERE.matcher(t).replaceAll(HIDDEN);
        t = TAG.matcher(t).replaceAll(HIDDEN);
        return STREET.matcher(t).replaceAll(HIDDEN);
    }

    private static String kept(String found, boolean harmless) {
        return harmless ? Matcher.quoteReplacement(found) : HIDDEN;
    }

    /** The wide letters and signs of East Asian keyboards as the ordinary ones they stand for. */
    private static String plainForms(String text) {
        StringBuilder made = new StringBuilder(text.length());
        for (char c : text.toCharArray()) made.append(c >= '\uff01' && c <= '\uff5e' ? (char) (c - '\uff01' + '!') : c);
        return made.toString();
    }
}
