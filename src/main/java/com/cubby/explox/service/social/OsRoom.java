package com.cubby.explox.service.social;

import com.cubby.explox.domain.Json;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/** One friend room: members, chat, whiteboard and a small shared game state. Guarded by {@link OsRoomService}. */
final class OsRoom {
    private static final int KEPT_MESSAGES = 100;
    private static final int KEPT_STROKES = 1_500;

    final Map<String, Long> members = new LinkedHashMap<>();
    private final Deque<ObjectNode> messages = new ArrayDeque<>();
    private final Deque<ObjectNode> strokes = new ArrayDeque<>();
    private int messageId;
    private int strokeId;
    private JsonNode state;
    private int stateVersion;
    long last;

    void say(String from, String text, long now) {
        messages.add(Json.object().put("id", ++messageId).put("from", from).put("text", text).put("ts", now));
        if (messages.size() > KEPT_MESSAGES) messages.removeFirst();
    }

    void clearBoard() {
        strokes.clear();
        strokes.add(Json.object().put("id", ++strokeId).put("clear", true));
    }

    void draw(JsonNode stroke) {
        ObjectNode s = Json.object().put("id", ++strokeId);
        for (String f : new String[] {"x0", "y0", "x1", "y1"}) {
            JsonNode v = stroke.path(f);
            s.set(f, Json.num(v.isNumber() ? Math.max(0, Math.min(1000, v.asDouble())) : 0));
        }
        String colour = stroke.path("c").asText("");
        s.put("c", colour.matches("#[0-9a-fA-F]{6}") ? colour : "#ffffff");
        double width = Json.number(stroke, "w", 0);
        s.set("w", Json.num(Math.max(1, Math.min(40, width == 0 ? 4 : width))));
        strokes.add(s);
        if (strokes.size() > KEPT_STROKES) strokes.removeFirst();
    }

    void share(JsonNode newState) {
        state = newState;
        stateVersion++;
    }

    /** Everything newer than what the caller says it already has. */
    ObjectNode view(double messageSince, double strokeSince, double stateSeen) {
        ObjectNode out = Json.object().put("ok", true);
        members.keySet().forEach(out.putArray("members")::add);
        var msgs = out.putArray("msgs");
        messages.stream().filter(m -> m.get("id").asInt() > messageSince).forEach(msgs::add);
        var drawn = out.putArray("strokes");
        strokes.stream().filter(s -> s.get("id").asInt() > strokeSince).forEach(drawn::add);
        if (stateVersion > stateSeen) out.set("state", state == null ? Json.MAPPER.nullNode() : state);
        return out.put("sver", stateVersion).put("mid", messageId).put("sid", strokeId);
    }
}
