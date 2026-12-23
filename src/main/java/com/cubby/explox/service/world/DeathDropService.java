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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Piles left where a player died. Whoever claims one first gets it, once. */
public final class DeathDropService {
    private static final String DOC = "deathDrops";
    private static final int MAX_DROPS = 500;
    private static final int MAX_LOOT_CHARS = 20_000;

    private final WorldRepository world;
    private final Clock clock;

    public DeathDropService(WorldRepository world, Clock clock) {
        this.world = world;
        this.clock = clock;
    }

    public JsonNode all() {
        return world.read(DOC).orElseGet(Json::object);
    }

    public void drop(JsonNode body) {
        Rejected.unless(Json.truthy(body.get("dropId")) && Json.truthy(body.get("owner"))
                && body.path("x").isNumber() && body.path("z").isNumber() && Json.truthy(body.get("loot"))
                && Json.write(body.get("loot")).length() <= MAX_LOOT_CHARS, Reason.INVALID);
        String id = Keys.storageKey(Json.text(body, "dropId"));
        ObjectNode drop = Json.object();
        for (String f : List.of("owner", "x", "z", "loot")) drop.set(f, body.get(f));
        drop.put("createdAt", clock.millis());
        trim();
        // Never overwrite: a second post with the same id could swap another player's loot.
        world.compute(DOC, id, old -> old == null ? Change.put(drop, null) : Change.keep(null));
    }

    public JsonNode claim(JsonNode body) {
        Rejected.unless(Json.truthy(body.get("dropId")), Reason.INVALID);
        String id = Keys.storageKey(Json.text(body, "dropId"));
        JsonNode taken = world.compute(DOC, id, old -> old == null ? Change.keep(null) : Change.remove(old));
        Rejected.unless(taken != null, Reason.NOT_FOUND, "already claimed");
        ObjectNode answer = Json.object().put("ok", true);
        answer.set("loot", taken.get("loot"));
        answer.set("owner", taken.get("owner"));
        return answer;
    }

    // Unclaimed piles would grow the shared document for ever, so the oldest go first.
    private void trim() {
        JsonNode drops = all();
        if (drops.size() < MAX_DROPS) return;
        List<Map.Entry<String, JsonNode>> entries = new ArrayList<>(drops.properties());
        entries.sort(Comparator.comparingLong(e -> e.getValue().path("createdAt").asLong()));
        world.remove(DOC, entries.subList(0, drops.size() - MAX_DROPS + 1).stream().map(Map.Entry::getKey).toList());
    }
}
