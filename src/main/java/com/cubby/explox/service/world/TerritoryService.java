package com.cubby.explox.service.world;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Keys;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Kill counts that capture territories. A territory is captured exactly once. */
public final class TerritoryService {
    private static final String DOC = "territories";
    private static final int MAX_TERRITORIES = 500;

    private final WorldRepository world;

    public TerritoryService(WorldRepository world) {
        this.world = world;
    }

    public JsonNode all() {
        return world.read(DOC).orElseGet(Json::object);
    }

    /** The old game says how many kills it takes. */
    public JsonNode hit(JsonNode body) {
        double threshold = Json.number(body, "threshold", 0);
        Rejected.unless(Json.truthy(body.get("name")) && Json.truthy(body.get("killerName")) && threshold > 0,
                Reason.INVALID);
        return hit(Json.text(body, "name"), Json.text(body, "killerName"), threshold);
    }

    JsonNode hit(String territory, String killer, double threshold) {
        String name = Keys.storageKey(territory);
        JsonNode known = all();
        Rejected.unless(known.has(name) || known.size() < MAX_TERRITORIES, Reason.INVALID);
        return world.compute(DOC, name, old -> {
            ObjectNode t = old == null ? Json.object() : old.deepCopy();
            long kills = t.path("kills").asLong() + 1;
            t.put("kills", kills);
            if (!t.has("captured")) t.put("captured", false).putNull("capturedBy");
            ObjectNode answer = Json.object().put("ok", true);
            if (t.path("captured").asBoolean()) {
                return Change.put(t, answer.put("captured", true).put("kills", kills).put("alreadyCaptured", true));
            }
            boolean captured = kills >= threshold;
            if (captured) t.put("captured", true).put("capturedBy", killer);
            return Change.put(t, answer.put("captured", captured).put("kills", kills).put("justCaptured", captured));
        });
    }
}
