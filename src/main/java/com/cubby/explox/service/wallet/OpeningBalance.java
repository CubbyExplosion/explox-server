package com.cubby.explox.service.wallet;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Purse;
import com.cubby.explox.domain.Wallet;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;

/** What an old save is worth when its owner first signs in the new way. This is the last time a save is believed. */
final class OpeningBalance {
    private static final long MOST = 1_000_000_000L;
    /** How the old saves wrote a number without end. */
    private static final String ENDLESS = "__Infinity__";
    /** The stock market is gone, so shares are paid back once, at the price every one of them started with. */
    private static final Map<String, Long> SHARES = Map.of("CUBY", 100L, "EXPL", 250L, "ROBO", 50L, "SNAK", 20L,
            "CARZ", 400L, "GAME", 150L);

    private OpeningBalance() {}

    static Wallet of(JsonNode save, JsonNode entitlements) {
        long shares = 0;
        for (var e : SHARES.entrySet()) shares += e.getValue() * Math.min(amount(save.path("myStocks"), e.getKey()), 10_000);
        return Wallet.of(purse(Math.min(MOST, amount(save, "sip") + shares), bought(entitlements, "sip")),
                purse(amount(save, "eliteCoins"), bought(entitlements, "elite")));
    }

    // Bought money is spent last, so what is left counts as bought up to the amount that was.
    private static Purse purse(long total, long everBought) {
        long bought = Math.min(total, everBought);
        return new Purse(total - bought, bought);
    }

    private static long bought(JsonNode entitlements, String field) {
        long sum = 0;
        for (JsonNode g : entitlements.path("pendingGrants")) {
            if (g.path("claimed").asBoolean()) sum = Math.min(MOST, sum + amount(g, field));
        }
        return sum;
    }

    private static long amount(JsonNode from, String field) {
        if (Json.text(from, field).equals(ENDLESS)) return MOST;
        return (long) Math.max(0, Math.min(MOST, Math.floor(Json.number(from, field, 0))));
    }
}
