package com.cubby.explox.service.social;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Keys;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reported chat messages, kept for the owner to look at, and players who may not talk for a while. */
public final class ModerationService {
    private static final String REPORTS = "chat_reports";
    private static final String MUTES = "chat_mutes";
    private static final int MAX_REPORTS = 500;
    private static final int HIDE_AFTER = 3;
    private static final long LONGEST_MUTE_HOURS = 24 * 365;
    private static final Set<String> REASONS = Set.of("rude", "personal", "scam", "other");

    private final WorldRepository world;
    private final Clock clock;

    public ModerationService(WorldRepository world, Clock clock) {
        this.world = world;
        this.clock = clock;
    }

    /** True when enough different players reported it that it should disappear until the owner has looked. */
    public boolean report(String reporter, JsonNode message, String reason) {
        String why = REASONS.contains(reason) ? reason : "other";
        trim();
        return world.compute(REPORTS, Keys.storageKey(message.path("id").asText()), old -> {
            ObjectNode r = old == null ? Json.object() : old.deepCopy();
            if (old == null) r.put("at", clock.millis()).set("message", message);
            if (r.withArray("reporters").valueStream().anyMatch(n -> n.asText().equals(reporter))) {
                return Change.keep(r.get("reporters").size() >= HIDE_AFTER);
            }
            r.withArray("reporters").add(reporter);
            r.withArray("reasons").add(why);
            return Change.put(r, r.get("reporters").size() >= HIDE_AFTER);
        });
    }

    public JsonNode reports() {
        ObjectNode answer = Json.object().put("ok", true);
        answer.set("reports", world.read(REPORTS).orElseGet(Json::object));
        return answer;
    }

    /** The message a report is about, or an empty one. */
    public JsonNode reported(String messageId) {
        return world.read(REPORTS).map(all -> all.path(messageId).path("message")).orElseGet(Json::object);
    }

    public void close(String messageId) {
        world.compute(REPORTS, Keys.storageKey(messageId), old -> Change.remove(null));
    }

    /** Zero hours lets the player talk again. */
    public void mute(String name, double hours) {
        Rejected.unless(!name.isEmpty() && name.length() <= 100 && hours >= 0 && hours <= LONGEST_MUTE_HOURS,
                Reason.INVALID);
        long until = clock.millis() + (long) (hours * Duration.ofHours(1).toMillis());
        world.compute(MUTES, Keys.ofName(name), old ->
                hours == 0 ? Change.remove(null) : Change.put(Json.num(until), null));
    }

    void requireNotMuted(String name) {
        JsonNode until = world.read(MUTES).map(m -> m.get(Keys.ofName(name))).orElse(null);
        Rejected.unless(until == null || until.asLong() <= clock.millis(), Reason.FORBIDDEN,
                "you cannot chat at the moment");
    }

    private void trim() {
        JsonNode all = world.read(REPORTS).orElseGet(Json::object);
        if (all.size() < MAX_REPORTS) return;
        List<String> oldest = all.properties().stream()
                .sorted(Comparator.comparingLong(e -> e.getValue().path("at").asLong())).limit(MAX_REPORTS / 10)
                .map(Map.Entry::getKey).toList();
        world.remove(REPORTS, oldest);
    }
}
