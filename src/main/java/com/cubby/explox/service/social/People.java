package com.cubby.explox.service.social;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** The lists of other players that are kept for each player, every name with the time it was put there. */
public enum People {
    FRIENDS("friends"),
    /** Whom I asked to be friends, still without a yes. */
    ASKED("asked"),
    ASKED_BY("askedBy"),
    /** Whom I said no to. They are not told, and their questions do not come through for a while. */
    REFUSED("refused"),
    /** Who wrote something I have not looked at yet. */
    NEWS("news");

    private final String field;

    People(String field) {
        this.field = field;
    }

    // A list and not a map, because a name may hold signs the database does not take in a field's name.
    public Map<String, Long> read(JsonNode stored) {
        Map<String, Long> all = new LinkedHashMap<>();
        stored.path(field).forEach(p -> all.put(p.path("name").asText(), p.path("at").asLong()));
        return Collections.unmodifiableMap(all);
    }

    public void put(ObjectNode stored, String name, long at) {
        drop(stored, name);
        stored.withArray(field).addObject().put("name", name).put("at", at);
    }

    public void drop(ObjectNode stored, String name) {
        dropIf(stored, name, Long.MIN_VALUE);
    }

    /** Forgets everybody who was put there before that time. */
    public void dropOlder(ObjectNode stored, long than) {
        dropIf(stored, null, than);
    }

    private void dropIf(ObjectNode stored, String name, long before) {
        if (!(stored.get(field) instanceof ArrayNode list)) return;
        for (var each = list.elements(); each.hasNext();) {
            JsonNode p = each.next();
            if (p.path("name").asText().equals(name) || p.path("at").asLong() < before) each.remove();
        }
        if (list.isEmpty()) stored.remove(field);
    }
}
