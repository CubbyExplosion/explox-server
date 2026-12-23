package com.cubby.explox.service.world;

import com.cubby.explox.domain.Allowance;
import com.cubby.explox.domain.Catalogs;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.util.Map;

/**
 * Forts everybody fights for together: first the gate, then the defenders. The server counts both and decides when a
 * fort falls. After a while it is taken back, so that everybody gets a turn.
 */
public final class FortService {
    /** Per player: requests, and what all of them together may do in a minute. */
    public record Limits(RateLimiter hits, Allowance gate, Allowance defenders) {}

    private static final String DOC = "forts";
    private static final int GATE_PER_HIT = 60;
    /** One explosion can take a few at once. */
    private static final int DEFENDERS_PER_HIT = 3;

    private final WorldRepository world;
    private final Map<String, Catalogs.Fort> catalog;
    private final Limits limits;
    private final Clock clock;

    public FortService(WorldRepository world, Map<String, Catalogs.Fort> catalog, Limits limits, Clock clock) {
        this.world = world;
        this.catalog = catalog;
        this.limits = limits;
        this.clock = clock;
    }

    public JsonNode all() {
        long now = now();
        JsonNode stored = world.read(DOC).orElseGet(Json::object);
        ObjectNode answer = Json.object();
        catalog.forEach((id, fort) -> answer.set(id, shown(fort, current(stored.get(id), fort, now))));
        return answer;
    }

    /** What the player did to the gate and to how many defenders. Only what counted is answered as {@code counted}. */
    public JsonNode hit(String player, JsonNode body) {
        String id = Json.text(body, "id");
        Catalogs.Fort fort = catalog.get(id);
        Rejected.unless(fort != null, Reason.NOT_FOUND, "no such fort");
        double gate = Json.number(body, "gate", 0);
        double defenders = Json.number(body, "defenders", 0);
        Rejected.unless(gate >= 0 && defenders >= 0 && gate + defenders > 0, Reason.INVALID);
        Rejected.unless(limits.hits().tryAcquire(player), Reason.TOO_MANY, "slow_down");
        long now = now();
        // Looked at first, so that nobody uses up their minute on what cannot count.
        JsonNode seen = current(world.read(DOC).orElseGet(Json::object).get(id), fort, now);
        long standing = seen.get("captured").asBoolean() ? 0 : seen.get("gate").asLong();
        long blow = limits.gate().take(player, (long) Math.min(Math.min(gate, GATE_PER_HIT), standing));
        boolean inside = standing == blow && !seen.get("captured").asBoolean();
        long beaten = inside ? limits.defenders().take(player, (long) Math.min(defenders, DEFENDERS_PER_HIT)) : 0;
        return world.compute(DOC, id, old -> strike(fort, current(old, fort, now), player, blow, beaten, now));
    }

    private static Change<JsonNode> strike(Catalogs.Fort fort, ObjectNode state, String player, long blow, long beaten,
                                           long now) {
        boolean open = !state.get("captured").asBoolean();
        long gate = state.get("gate").asLong();
        long blowCounted = open ? Math.min(blow, gate) : 0;
        // Nobody reaches the defenders while the gate stands.
        long left = open && gate == blowCounted ? fort.needed() - state.get("beaten").asLong() : 0;
        long beatenCounted = Math.min(beaten, left);
        boolean captured = beatenCounted > 0 && beatenCounted == left;
        state.put("gate", gate - blowCounted).put("beaten", state.get("beaten").asLong() + beatenCounted);
        if (captured) state.put("captured", true).put("capturedBy", player).put("backAt", now + fort.backAfter());
        ObjectNode answer = shown(fort, state).put("ok", true).put("justCaptured", captured);
        answer.putObject("counted").put("gate", blowCounted).put("defenders", beatenCounted);
        return blowCounted + beatenCounted > 0 ? Change.put(state, answer) : Change.keep(answer);
    }

    /** A copy of what is stored, or a fresh round when there is nothing or the last one is over. */
    private static ObjectNode current(JsonNode stored, Catalogs.Fort fort, long now) {
        boolean over = stored != null && stored.path("captured").asBoolean() && now >= stored.path("backAt").asLong();
        if (stored != null && !over) return stored.deepCopy();
        long round = stored == null ? 1 : stored.path("round").asLong() + 1;
        return Json.object().put("round", round).put("gate", (long) fort.gate()).put("beaten", 0L)
                .put("captured", false).putNull("capturedBy").put("backAt", 0L);
    }

    private static ObjectNode shown(Catalogs.Fort fort, ObjectNode state) {
        return Json.object().put("name", fort.name()).put("gateMax", fort.gate()).put("needed", fort.needed())
                .setAll(state);
    }

    private long now() {
        return clock.millis() / 1000;
    }
}
