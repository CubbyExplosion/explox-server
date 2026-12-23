package com.cubby.explox.service.social;

import com.cubby.explox.domain.ChatFilter;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Cubby OS friend rooms: friends type the same code. Held in memory. */
public final class OsRoomService {
    private static final long IDLE_MS = Duration.ofMinutes(30).toMillis();
    private static final long MEMBER_MS = 6_000;
    private static final int MAX_ROOMS = 500;
    private static final int MAX_MEMBERS = 12;
    private static final int MAX_STROKES_PER_CALL = 60;
    private static final int MAX_STATE_CHARS = 2_000;

    private final Map<String, OsRoom> rooms = new HashMap<>();
    private final ChatFilter filter;
    private final RateLimiter talk;
    private final RateLimiter joins;
    private final boolean chatOpen;
    private final Clock clock;

    public OsRoomService(ChatFilter filter, RateLimiter talk, RateLimiter joins, boolean chatOpen, Clock clock) {
        this.filter = filter;
        this.talk = talk;
        this.joins = joins;
        this.chatOpen = chatOpen;
        this.clock = clock;
    }

    public synchronized JsonNode visit(JsonNode body, String client) {
        String code = Json.text(body, "room").toUpperCase(Locale.ROOT);
        String name = Json.text(body, "name").replaceAll("[^A-Za-z0-9_ ]", "").strip();
        name = name.substring(0, Math.min(14, name.length()));
        Rejected.unless(code.matches("[A-Z0-9]{3,8}") && !name.isEmpty() && filter.isClean(name), Reason.INVALID);
        long now = clock.millis();
        rooms.values().removeIf(r -> now - r.last > IDLE_MS);
        // Codes are short, so trying them one after another to find strangers' rooms must be slow.
        boolean inside = rooms.containsKey(code) && rooms.get(code).members.containsKey(name);
        Rejected.unless(inside || joins.tryAcquire(client), Reason.TOO_MANY, "slow_down");
        Rejected.unless(rooms.containsKey(code) || rooms.size() < MAX_ROOMS, Reason.UNAVAILABLE, "busy");
        OsRoom room = rooms.computeIfAbsent(code, k -> new OsRoom());
        room.members.values().removeIf(seen -> now - seen > MEMBER_MS);
        Rejected.unless(room.members.containsKey(name) || room.members.size() < MAX_MEMBERS, Reason.FORBIDDEN, "full");
        room.last = now;
        room.members.put(name, now);
        apply(room, name, body, now);
        return room.view(Json.number(body, "msgSince", 0), Json.number(body, "strokeSince", 0),
                Json.number(body, "stateVer", 0));
    }

    private void apply(OsRoom room, String name, JsonNode body, long now) {
        if (chatOpen && Json.truthy(body.get("say"))) {
            Rejected.unless(talk.tryAcquire("os:" + name), Reason.TOO_MANY, "slow_down");
            String said = Json.text(body, "say");
            String text = filter.clean(said.substring(0, Math.min(300, said.length())));
            if (!text.isBlank()) room.say(name, text, now);
        }
        if (Json.truthy(body.get("clear"))) room.clearBoard();
        int drawn = 0;
        for (JsonNode stroke : body.path("strokes")) {
            if (++drawn > MAX_STROKES_PER_CALL) break;
            if (stroke.isContainerNode()) room.draw(stroke);
        }
        JsonNode state = body.get("state");
        if (state != null && !state.isNull() && Json.write(state).length() < MAX_STATE_CHARS) room.share(state);
    }
}
