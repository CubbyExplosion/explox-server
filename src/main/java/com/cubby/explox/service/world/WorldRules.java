package com.cubby.explox.service.world;

import com.cubby.explox.domain.Catalogs;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;

/**
 * Fighting the shared bosses and for the territories as a signed-in player. How strong they are is decided here, not
 * by the game, and no single hit can be worth more than a tenth of a boss.
 */
public final class WorldRules {
    /** @param kills per player, slower than hits */
    public record Limits(RateLimiter hits, RateLimiter kills) {}

    private static final double MOST_OF_A_BOSS = 0.1;

    private final BossService bosses;
    private final TerritoryService territories;
    private final Catalogs.World catalog;
    private final Limits limits;

    public WorldRules(BossService bosses, TerritoryService territories, Catalogs.World catalog, Limits limits) {
        this.bosses = bosses;
        this.territories = territories;
        this.catalog = catalog;
        this.limits = limits;
    }

    public JsonNode hitBoss(String player, JsonNode body) {
        String name = bossName(Json.text(body, "name"));
        Catalogs.Boss boss = catalog.bosses().get(name);
        Rejected.unless(boss != null, Reason.NOT_FOUND, "no such boss");
        double damage = Json.number(body, "damage", -1);
        Rejected.unless(damage >= 0, Reason.INVALID);
        Rejected.unless(limits.hits().tryAcquire(player), Reason.TOO_MANY, "slow_down");
        return bosses.hit(name, rules(boss), damage);
    }

    /** All of them by their newer ids, also those nobody has fought yet. */
    public JsonNode bosses() {
        JsonNode fought = bosses.all();
        ObjectNode answer = Json.object();
        catalog.bosses().forEach((name, boss) -> {
            JsonNode state = fought.has(name) ? fought.get(name) : BossService.fresh(boss.health());
            answer.putObject(boss.id()).put("name", name).setAll((ObjectNode) state);
        });
        return answer;
    }

    /** Games say either the name or the newer id. */
    private String bossName(String said) {
        return catalog.bosses().entrySet().stream().filter(e -> e.getValue().id().equals(said)).map(Map.Entry::getKey)
                .findFirst().orElse(said);
    }

    private static BossService.Rules rules(Catalogs.Boss boss) {
        return new BossService.Rules(boss.health(), boss.backAfter(), MOST_OF_A_BOSS);
    }

    public JsonNode hitTerritory(String player, JsonNode body) {
        String name = Json.text(body, "name");
        Integer kills = catalog.territories().get(name);
        Rejected.unless(kills != null, Reason.NOT_FOUND, "no such territory");
        Rejected.unless(limits.kills().tryAcquire(player), Reason.TOO_MANY, "slow_down");
        return territories.hit(name, player, kills);
    }
}
