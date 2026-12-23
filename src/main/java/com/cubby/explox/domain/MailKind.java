package com.cubby.explox.domain;

import java.util.Set;

/** What sort of mail one game may send another, and who may send it. */
public final class MailKind {
    /** Moves in games between players, invitations and messages. */
    private static final Set<String> PLAYER = Set.of("ffa_hit", "ffa_kill", "hitman_hit", "hitman_kill_confirmed", "job_offer", "job_accept",
            "job_decline", "job_quit", "job_fired", "job_delivery", "dev_talk", "custom_bundle_request", "trash_item",
            "throneHit");
    public static final String DUEL_CHALLENGE = "duel_challenge";
    public static final String DUEL_ACCEPT = "duel_accept";
    public static final String DUEL_DECLINE = "duel_decline";
    public static final String DUEL_HIT = "duel_hit";
    public static final String DUEL_END = "duel_end";
    /** Moves in a duel, which the server judges before the other player hears of them. */
    private static final Set<String> DUEL = Set.of(DUEL_CHALLENGE, DUEL_ACCEPT, DUEL_DECLINE, DUEL_HIT, DUEL_END);
    private static final Set<String> OWNER = Set.of("custom_bundle_quote", "custom_bundle_declined");
    /** Only sent by the server, together with the money itself. */
    private static final Set<String> MONEY = Set.of("sip_gift", "store_sale", "listing_sale", "trash_deposit");
    /** The game shows this one as a payment button. */
    public static final String QUOTE = "custom_bundle_quote";
    public static final String TO_DEVELOPER = "dev_talk";
    public static final String GIFT = "sip_gift";
    /** Tells a player that their land was bought. Only the server sends it. */
    public static final String LAND_SALE = "land_sale";

    /** Only the server sends these, without any words in them: they say that there is something to look at. */
    public static final String FRIEND_ASK = "friend_ask";
    public static final String FRIEND_YES = "friend_yes";
    public static final String FRIEND_MESSAGE = "friend_message";
    /** Something of yours was bought. The server sends it when that happened in a store it keeps. */
    public static final String STORE_SALE = "store_sale";
    /** News of a job between players. Only the server sends it, and it only says that something is worth a look. */
    public static final String JOB_NEWS = "job_news";

    private MailKind() {}

    public static boolean fromPlayers(String kind) {
        return PLAYER.contains(kind);
    }

    public static boolean duel(String kind) {
        return DUEL.contains(kind);
    }

    public static boolean fromOwner(String kind) {
        return OWNER.contains(kind);
    }

    /** Arrives even from somebody blocked meanwhile, because S.I.P. came with it. */
    public static boolean tellsOfMoney(String kind) {
        return money(kind) || kind.equals(LAND_SALE);
    }

    public static boolean money(String kind) {
        return MONEY.contains(kind);
    }
}
