package com.cubby.explox.service.live;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.util.List;
import java.util.Map;

/** The one world event running at a time. */
public final class EventService {
    private static final long MAX_SECONDS = 3_600;
    private static final int MAX_CHARS = 8_000;

    private final RateLimiter perPlayer;
    private final Clock clock;
    private ObjectNode current;

    public EventService(RateLimiter perPlayer, Clock clock) {
        this.perPlayer = perPlayer;
        this.clock = clock;
    }

    public synchronized JsonNode start(JsonNode body) {
        double seconds = Json.number(body, "durationSec", 0);
        Rejected.unless(Json.truthy(body.get("type")) && Json.truthy(body.get("startedBy")) && seconds > 0
                && Json.write(body).length() <= MAX_CHARS, Reason.INVALID);
        if (current() != null) throw new Rejected(Reason.CONFLICT, "event_active", Map.of("event", current));
        long now = now();
        ObjectNode event = Json.object();
        event.set("type", body.get("type"));
        event.set("startedBy", body.get("startedBy"));
        event.put("startedAt", now);
        // Capped so that one player cannot block events for everybody for ever.
        event.put("endsAt", now + (long) Math.ceil(Math.min(seconds, MAX_SECONDS)));
        event.set("data", Json.truthy(body.get("data")) ? body.get("data") : Json.object());
        current = event;
        return Json.object().put("ok", true).set("event", event);
    }

    /** A signed-in player starts one. The games know what each type looks like, so only the place is passed on. */
    public JsonNode startAs(String player, JsonNode body) {
        String type = Json.text(body, "type");
        Rejected.unless(type.matches("[A-Za-z0-9_-]{1,40}"), Reason.INVALID);
        if (current() == null) Rejected.unless(perPlayer.tryAcquire(player), Reason.TOO_MANY, "slow_down");
        ObjectNode event = Json.object().put("type", type).put("startedBy", player);
        event.set("durationSec", Json.num(Json.number(body, "durationSec", 0)));
        ObjectNode place = event.putObject("data");
        for (String f : List.of("x", "z")) place.set(f, Json.num(Json.number(body, f, 0)));
        return start(event);
    }

    /** Null when nothing is running. */
    public synchronized JsonNode current() {
        if (current != null && current.path("endsAt").asLong() <= now()) current = null;
        return current;
    }

    private long now() {
        return clock.millis() / 1000;
    }
}
