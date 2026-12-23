package com.cubby.explox.service.world;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Keys;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;

/** Explox's shared bosses. A beaten boss returns stronger after a while, checked when somebody asks. */
public final class BossService {
    static final long RESPAWN_SECONDS = 600;
    private static final String DOC = "bosses";
    private static final int MAX_BOSSES = 200;
    private static final double MAX_BOSS_HP = 1e12;
    private static final double GROWTH = 0.2;
    /** The reward stays the same, so a boss must not become endless work: after ten defeats it stops growing. */
    private static final double MOST_GROWTH = 3;

    /** @param mostPerHit the share of its full health that one hit can take */
    record Rules(double health, long backAfter, double mostPerHit) {}

    private final WorldRepository world;
    private final Clock clock;

    public BossService(WorldRepository world, Clock clock) {
        this.world = world;
        this.clock = clock;
    }

    public JsonNode all() {
        long now = now();
        JsonNode bosses = world.read(DOC).orElseGet(Json::object);
        bosses.properties().forEach(e -> {
            if (outdated(e.getValue(), now)) {
                world.compute(DOC, e.getKey(), b -> b != null && outdated(b, now) ? Change.put(current(b, now), null)
                        : Change.keep(null));
            }
        });
        return world.read(DOC).orElseGet(Json::object);
    }

    /** The old game says how strong the boss is. */
    public JsonNode hit(JsonNode body) {
        Rejected.unless(Json.truthy(body.get("name")) && Json.truthy(body.get("maxHp")) && body.has("damage"),
                Reason.INVALID);
        return hit(Json.text(body, "name"), new Rules(Json.number(body, "maxHp", 0), RESPAWN_SECONDS, 1),
                Json.number(body, "damage", -1));
    }

    JsonNode hit(String boss, Rules rules, double damage) {
        String name = Keys.storageKey(boss);
        // Negative damage used to heal the boss without limit.
        Rejected.unless(rules.health() > 0 && rules.health() <= MAX_BOSS_HP && damage >= 0, Reason.INVALID);
        JsonNode known = world.read(DOC).orElseGet(Json::object);
        Rejected.unless(known.has(name) || known.size() < MAX_BOSSES, Reason.INVALID);
        long now = now();
        return world.compute(DOC, name, old -> strike(old, rules, damage, now));
    }

    private Change<JsonNode> strike(JsonNode old, Rules rules, double damage, long now) {
        ObjectNode boss = current(old == null ? fresh(rules.health()) : old, now);
        boolean defeated = false;
        if (boss.path("alive").asBoolean()) {
            double hp = boss.path("hp").asDouble()
                    - Math.min(damage, boss.path("maxHp").asDouble() * rules.mostPerHit());
            boss.set("hp", Json.num(hp));
            defeated = hp <= 0;
            if (defeated) {
                boss.put("alive", false).put("respawnAt", now + rules.backAfter());
                boss.put("defeats", boss.path("defeats").asLong() + 1);
                boss.put("level", boss.path("level").asLong() + 1);
            }
        }
        ObjectNode answer = boss.deepCopy().put("justDefeated", defeated);
        return Change.put(boss, answer);
    }

    static ObjectNode fresh(double maxHp) {
        ObjectNode boss = Json.object();
        boss.set("hp", Json.num(maxHp));
        boss.set("maxHp", Json.num(maxHp));
        boss.set("baseMaxHp", Json.num(maxHp));
        return boss.put("alive", true).put("level", 0).put("defeats", 0).put("respawnAt", 0);
    }

    private static boolean due(JsonNode boss, long now) {
        long at = boss.path("respawnAt").asLong();
        return !boss.path("alive").asBoolean() && at > 0 && now >= at;
    }

    private static boolean outdated(JsonNode boss, long now) {
        return due(boss, now) || boss.path("maxHp").asDouble() > base(boss) * MOST_GROWTH;
    }

    /** A copy as it is at this moment: returned if its time has come, and never stronger than the ceiling. */
    private static ObjectNode current(JsonNode old, long now) {
        ObjectNode boss = old.deepCopy();
        double ceiling = base(boss) * MOST_GROWTH;
        if (due(boss, now)) {
            JsonNode hp = Json.num(Math.round(Math.min(ceiling, base(boss) * (1 + boss.path("level").asDouble() * GROWTH))));
            boss.put("alive", true).set("maxHp", hp);
            boss.set("hp", hp);
        } else if (boss.path("maxHp").asDouble() > ceiling) {
            boss.set("maxHp", Json.num(ceiling));
            boss.set("hp", Json.num(Math.min(ceiling, boss.path("hp").asDouble())));
        }
        return boss;
    }

    private static double base(JsonNode boss) {
        double base = boss.path("baseMaxHp").asDouble();
        return base > 0 ? base : boss.path("maxHp").asDouble();
    }

    private long now() {
        return clock.millis() / 1000;
    }
}
