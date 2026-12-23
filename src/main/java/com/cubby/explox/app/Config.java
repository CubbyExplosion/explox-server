package com.cubby.explox.app;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Every setting, read once from environment variables and checked. Empty strings mean "not set". */
public record Config(int port, String store, String mongoUri, String mongoDb,
                     String stripeKey, String stripeWebhookSecret, String exworldStripeKey, boolean shopOpen,
                     String adminCheckoutSecret, String contactOwnerKey, String exworldAdminSecret,
                     Accounts accounts, boolean chatOpen, Ai ai, String publicUrl, String clientIpHeader, int proxyHops, int requestsPerMinute) {
    /**
     * @param oldRoutes       the routes of the old games, which let anybody act as anybody
     * @param giftsAfterHours how old an account must be before it can pay other players
     */
    public record Accounts(boolean oldRoutes, boolean protectOldPasswords, Set<String> owners, int sipPerDay,
                           int elitePerDay, int giftsAfterHours) {}

    public record Ai(String openAiKey, String imageSource, String imageModel, int imagesPerHour, int imagesPerDay,
                     String chatModel, int chatsPerHour, int chatsPerDay, boolean tutorOn, String tutorKey,
                     String tutorModel, int tutorPerHour, int tutorPerDay) {}

    /** Where Atlas leaves room for the password in the address it shows. */
    private static final String PASSWORD_PLACE = "<db_password>";
    private static final int DAY_HOURS = 24;

    /** Without a path. Unprotected http only for trying things on this computer. */
    private static final Pattern OWN_ADDRESS =
            Pattern.compile("https://[A-Za-z0-9.-]+(:\\d{1,5})?|http://(localhost|127\\.0\\.0\\.1)(:\\d{1,5})?");

    public static Config from(Map<String, String> env) {
        Reader r = new Reader(env);
        Config c = new Config(r.number("PORT", 4501, 0, 65535), r.text("EXPLOX_STORE", "mongo"),
                r.databaseAddress(), r.text("MONGODB_DB", "explox"), r.text("STRIPE_SECRET_KEY", ""),
                r.text("STRIPE_WEBHOOK_SECRET", ""), r.text("EXWORLD_STRIPE_KEY", ""),
                r.text("EXWORLD_SHOP", "").equals("on"), r.text("ADMIN_CHECKOUT_SECRET", ""),
                r.text("CONTACT_OWNER_KEY", ""), r.text("EXWORLD_ADMIN_SECRET", ""),
                new Accounts(r.onOff("LEGACY_INSECURE_ROUTES", false), r.onOff("PROTECT_OLD_PASSWORDS", false),
                        r.names("OWNER_ACCOUNTS"), r.number("EARN_SIP_PER_DAY", 50_000, 0, 1_000_000_000),
                        r.number("EARN_ELITE_PER_DAY", 500, 0, 1_000_000_000),
                        r.number("GIFTS_AFTER_HOURS", DAY_HOURS, 0, 30 * DAY_HOURS)),
                r.onOff("CHAT", true),
                new Ai(r.text("OPENAI_API_KEY", ""), r.text("SUIN_IMAGE_SOURCE", "openai"),
                        r.text("SUIN_IMAGE_MODEL", "dall-e-3"), r.number("SUIN_IMAGE_PER_HOUR", 6, 1, 1000),
                        r.number("SUIN_IMAGE_DAILY_MAX", 40, 1, 100_000), r.text("SUIN_CHAT_MODEL", "gpt-4o-mini"),
                        r.number("SUIN_CHAT_PER_HOUR", 20, 1, 1000), r.number("SUIN_CHAT_DAILY_MAX", 300, 1, 100_000),
                        r.text("PRINTLAB_AI_ON", "").equals("on"), r.text("PRINTLAB_AI_KEY", ""),
                        r.text("PRINTLAB_AI_MODEL", "claude-haiku-5-5"),
                        r.number("PRINTLAB_AI_PER_HOUR", 30, 1, 1000),
                        r.number("PRINTLAB_AI_DAILY", 400, 1, 100_000)),
                r.text("PUBLIC_URL", "").replaceAll("/$", ""), r.text("CLIENT_IP_HEADER", ""), r.number("TRUSTED_PROXY_HOPS", 1, 0, 10),
                r.number("RATE_LIMIT_PER_MINUTE", 3000, 10, 1_000_000));
        r.check(!c.accounts.oldRoutes || !c.accounts.protectOldPasswords,
                "PROTECT_OLD_PASSWORDS locks out the old games: switch LEGACY_INSECURE_ROUTES off first");
        r.check(c.store.equals("mongo") || c.store.equals("memory"), "EXPLOX_STORE must be mongo or memory");
        r.check(!c.store.equals("mongo") || !c.mongoUri.isEmpty(), "MONGODB_URI is missing");
        // With nothing saved to disk, a real payment would be lost at the next restart.
        r.check(!c.store.equals("memory") || !(c.stripeKey.startsWith("sk_live_")
                || c.exworldStripeKey.startsWith("sk_live_")), "live payment keys cannot be used with EXPLOX_STORE=memory");
        r.check(c.store.equals("memory") || c.accounts.giftsAfterHours >= DAY_HOURS,
                "GIFTS_AFTER_HOURS below 24 is only for trying things out with EXPLOX_STORE=memory");
        r.check(c.publicUrl.isEmpty() || OWN_ADDRESS.matcher(c.publicUrl).matches(),
                "PUBLIC_URL must be this server's address, like https://example.com");
        r.check(c.ai.imageSource.equals("openai") || c.ai.imageSource.equals("free"),
                "SUIN_IMAGE_SOURCE must be openai or free");
        if (!r.problems.isEmpty()) throw new IllegalArgumentException(String.join("; ", r.problems));
        return c;
    }

    /** Never print secrets. */
    @Override
    public String toString() {
        return "Config[port=" + port + ", store=" + store + "]";
    }

    private static final class Reader {
        private final Map<String, String> env;
        final List<String> problems = new ArrayList<>();

        Reader(Map<String, String> env) {
            this.env = env;
        }

        String text(String name, String fallback) {
            String v = env.get(name);
            return v == null || v.isBlank() ? fallback : v.strip();
        }

        /**
         * MONGODB_URI, with MONGODB_PASSWORD in its place if it was left out. A password may then hold any
         * character, and only one short setting is secret.
         */
        String databaseAddress() {
            String address = text("MONGODB_URI", "");
            if (!address.contains(PASSWORD_PLACE)) return address;
            String password = text("MONGODB_PASSWORD", "");
            check(!password.isEmpty(), "MONGODB_PASSWORD is missing");
            String safe = URLEncoder.encode(password, StandardCharsets.UTF_8).replace("+", "%20");
            return address.replace(PASSWORD_PLACE, safe);
        }

        /** Refuses anything else, so that a typing mistake cannot leave a safety switch in the wrong position. */
        boolean onOff(String name, boolean fallback) {
            String v = text(name, fallback ? "on" : "off");
            check(v.equals("on") || v.equals("off"), name + " must be on or off");
            return v.equals("on");
        }

        /** Account names between commas, capitals included: "TEST" and "test" can be two different people. */
        Set<String> names(String name) {
            return Arrays.stream(text(name, "").split(",")).map(String::strip)
                    .filter(s -> !s.isEmpty()).collect(Collectors.toUnmodifiableSet());
        }

        int number(String name, int fallback, int min, int max) {
            String v = text(name, "");
            if (v.isEmpty()) return fallback;
            try {
                int n = Integer.parseInt(v);
                if (n >= min && n <= max) return n;
            } catch (NumberFormatException e) {
                // reported below with the other bad values
            }
            problems.add(name + " must be a whole number from " + min + " to " + max);
            return fallback;
        }

        void check(boolean ok, String problem) {
            if (!ok) problems.add(problem);
        }
    }
}
