package com.cubby.explox.service.account;

import com.cubby.explox.domain.Json;
import com.cubby.explox.repository.AccountRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/** The public account list and "who has the most" records. */
public final class LeaderboardService {
    private static final long CACHE_MS = 60_000;
    private static final long WEEK_MS = 7 * 86_400_000L;
    private static final Map<String, ToDoubleFunction<JsonNode>> STATS = stats();

    private record Record(String holder, double value) {}

    private final AccountRepository accounts;
    private final Clock clock;
    private JsonNode records;
    private JsonNode count;
    private long recordsAt;

    public LeaderboardService(AccountRepository accounts, Clock clock) {
        this.accounts = accounts;
        this.clock = clock;
    }

    public JsonNode users() {
        ArrayNode list = Json.array();
        accounts.forEach(a -> {
            ObjectNode u = list.addObject().put("name", a.name());
            JsonNode sip = a.data() == null ? null : a.data().get("sip");
            u.set("sip", sip == null ? Json.num(0) : sip);
            u.put("signupAt", a.signupAt());
            u.put("lastPlayedAt", a.lastPlayedAt());
        });
        return list;
    }

    /** How many accounts there are, without saying whose. */
    public synchronized JsonNode count() {
        refresh();
        return count;
    }

    public synchronized JsonNode leaderboard() {
        refresh();
        return records;
    }

    // Reading every save is the costliest thing there is, so the answers are reused for a while.
    private void refresh() {
        long now = clock.millis();
        if (records != null && now - recordsAt < CACHE_MS) return;
        int[] players = new int[2];
        Map<String, Record> best = new LinkedHashMap<>();
        STATS.keySet().forEach(stat -> best.put(stat, new Record(null, 0)));
        accounts.forEach(a -> {
            players[0]++;
            if (a.signupAt() != null && now - a.signupAt() < WEEK_MS) players[1]++;
            STATS.forEach((key, stat) -> {
                double value = a.data() == null ? 0 : stat.applyAsDouble(a.data());
                if (value > best.get(key).value()) best.put(key, new Record(a.name(), value));
            });
        });
        ObjectNode result = Json.object();
        best.forEach((key, r) -> result.putObject(key).put("holder", r.holder()).set("value", Json.num(r.value())));
        records = result;
        count = Json.object().put("ok", true).put("players", players[0]).put("newThisWeek", players[1]);
        recordsAt = now;
    }

    private static Map<String, ToDoubleFunction<JsonNode>> stats() {
        Map<String, ToDoubleFunction<JsonNode>> m = new LinkedHashMap<>();
        m.put("peakSip", d -> Math.max(number(d, "peakSip"), number(d, "sip")));
        m.put("peakElite", d -> Math.max(number(d, "peakElite"), number(d, "eliteCoins")));
        for (String f : List.of("eliteLevel", "totalBossesDefeated", "totalQuestsCompleted",
                "totalContractsCompleted", "playTimeSeconds")) m.put(f, d -> number(d, f));
        m.put("ownedWeapons", d -> length(d, "ownedWeapons"));
        for (String f : List.of("lifetimeRobotKills", "lifetimeRogueKills", "lifetimeWarHits", "killerDefeats",
                "ffaKills")) m.put(f, d -> number(d, f));
        for (String f : List.of("ownedCars", "ownedComputers", "ownedFurniture", "ownedSkins", "ownedArmor",
                "ownedItems", "friends", "children", "ownedStaff", "myUploads")) m.put(f, d -> length(d, f));
        m.put("mySubscribers", d -> number(d, "mySubscribers"));
        m.put("ownedLand", d -> length(d, "ownedLand"));
        m.put("buildings", d -> {
            double sum = 0;
            for (JsonNode plot : d.path("plotBuildings")) sum += plot.isArray() ? plot.size() : 0;
            return sum;
        });
        m.put("storeSalesCount", d -> number(d, "storeSalesCount"));
        m.put("installedApps", d -> length(d, "installedApps"));
        return m;
    }

    private static double number(JsonNode data, String field) {
        JsonNode n = data.path(field);
        return n.isNumber() ? n.doubleValue() : 0;
    }

    private static double length(JsonNode data, String field) {
        JsonNode n = data.path(field);
        return n.isArray() ? n.size() : 0;
    }
}
