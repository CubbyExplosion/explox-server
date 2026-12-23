package com.cubby.explox.domain;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Password rules. New passwords arrive as typed and are stored behind a strong hash. The old browser games sent a
 * weak scramble instead ("h_..."), which the old server stored as it was: that scramble can be recomputed here from
 * the typed password, so an old account is moved to the strong hash the first time its owner signs in.
 */
public final class Passwords {
    private static final int MIN = 8;
    private static final int MAX = 128;
    /** Marks a strong hash of a scramble, made before its owner came back. */
    private static final String WRAPPED = "scramble:";
    private static final Pattern BROWSER_SCRAMBLE = Pattern.compile("h_[0-9a-f]{8}_\\d+");
    private static final Set<String> TOO_COMMON = Set.of("password", "password1", "passw0rd", "12345678", "123456789",
            "1234567890", "87654321", "11111111", "00000000", "qwertyui", "qwertyuiop", "qwerty123", "abcd1234",
            "abc12345", "iloveyou", "football", "baseball", "sunshine", "princess", "superman", "minecraft", "roblox123",
            "exploxexplox", "explox123");

    private final PasswordHasher hasher;
    // Something to check when there is no such account, so that the answer takes the same time.
    private final String decoy;

    public Passwords(PasswordHasher hasher) {
        this.hasher = hasher;
        this.decoy = hasher.hash("nobody has this one");
    }

    /** Refuses a new password that is too short, too long or one of the first anybody would guess. */
    public void requireGood(String name, String password) {
        Rejected.unless(password.length() >= MIN && password.length() <= MAX, Reason.INVALID,
                "a password needs " + MIN + " to " + MAX + " characters");
        String lower = password.toLowerCase(Locale.ROOT);
        Rejected.unless(!TOO_COMMON.contains(lower) && !lower.equals(name.toLowerCase(Locale.ROOT))
                && password.chars().distinct().count() > 2, Reason.INVALID, "that password is too easy to guess");
    }

    public String protect(String password) {
        return hasher.hash(password);
    }

    /** Whether the account left the old games behind: their routes may no longer touch it. */
    public boolean isProtected(String stored) {
        return stored != null && (hasher.made(stored) || stored.startsWith(WRAPPED));
    }

    /** Whether a successful sign-in should store the typed password again, behind the current hash. */
    public boolean needsUpgrade(String stored) {
        return !hasher.made(stored);
    }

    /** Puts an old stored password (a scramble, or for EXGUN the plain password) behind the strong hash. */
    public String protectOld(String stored) {
        return BROWSER_SCRAMBLE.matcher(stored).matches() ? WRAPPED + hasher.hash(stored) : hasher.hash(stored);
    }

    /** Checks a typed password against either form. An account without a stored password never matches. */
    public boolean matches(String stored, String typed) {
        // Longer ones cannot be anybody's, and hashing them would only cost time.
        String given = typed.length() <= MAX ? typed : "";
        if (stored != null && hasher.made(stored)) return hasher.matches(stored, given) && !given.isEmpty();
        if (stored != null && stored.startsWith(WRAPPED)) {
            return hasher.matches(stored.substring(WRAPPED.length()), browserScramble(given)) && !given.isEmpty();
        }
        hasher.matches(decoy, given);
        if (stored == null || given.isEmpty()) return false;
        return Secrets.matches(stored, BROWSER_SCRAMBLE.matcher(stored).matches() ? browserScramble(given) : given);
    }

    /** What an old browser game may store: never something that would later be taken for a strong hash. */
    public boolean acceptableFromOldGame(String scrambled) {
        return !scrambled.isEmpty() && scrambled.length() <= 200 && !isProtected(scrambled);
    }

    /** The old login: the scramble itself is the password. Never opens an account that has a strong hash. */
    public boolean matchesOldGame(String stored, String scrambled) {
        return stored != null && !isProtected(stored) && Secrets.matches(stored, scrambled);
    }

    /** The browser games' hashPassword(), character for character. */
    static String browserScramble(String password) {
        int h = 5381;
        long sum = 0;
        for (char c : password.toCharArray()) {
            h = (h * 33) ^ c;
            sum += c;
        }
        return "h_" + String.format("%08x", h) + "_" + sum;
    }
}
