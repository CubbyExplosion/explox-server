package com.cubby.explox.service.social;

import com.cubby.explox.domain.Json;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** Where each player's choices about others are kept: one document a player. Everybody who needs them asks here. */
public final class SocialStore {
    /** What one player chose, as it was at {@code readAt}. */
    public record Choices(boolean chatOff, boolean jobsOn, Set<String> blocked, Map<People, Map<String, Long>> people, long readAt) {
        public Map<String, Long> list(People which) {
            return people.get(which);
        }

        public boolean has(People which, String name) {
            return people.get(which).containsKey(name);
        }
    }

    // Every look at who is playing asks about everybody there, so choices just read are not read again.
    private static final long REMEMBER_MS = Duration.ofMinutes(1).toMillis();
    private static final int MAX_REMEMBERED = 5_000;

    private final WorldRepository world;
    private final Clock clock;
    private final ConcurrentHashMap<String, Choices> recent = new ConcurrentHashMap<>();

    public SocialStore(WorldRepository world, Clock clock) {
        this.world = world;
        this.clock = clock;
    }

    public Choices of(String name) {
        Choices known = recent.get(name);
        if (known != null && clock.millis() - known.readAt() < REMEMBER_MS) return known;
        if (recent.size() >= MAX_REMEMBERED) recent.clear();
        // Inside the map's own lock for this name, so an older answer can never replace a newer one.
        return recent.compute(name, (n, old) -> read(world.read(doc(n)).orElseGet(Json::object)));
    }

    /** Changes one player's document as one step. The edit may run more than once, and must not come back here. */
    public <R> R update(String name, Function<ObjectNode, R> edit) {
        record Done<T>(JsonNode stored, T result) {}
        @SuppressWarnings("unchecked")
        Done<R>[] done = new Done[1];
        recent.compute(name, (n, known) -> {
            done[0] = world.compute(doc(n), null, old -> {
                ObjectNode c = old == null ? Json.object() : old.deepCopy();
                Done<R> made = new Done<>(c, edit.apply(c));
                return c.equals(old) ? Change.keep(made) : Change.put(c, made);
            });
            return read(done[0].stored());
        });
        return done[0].result();
    }

    private Choices read(JsonNode stored) {
        Set<String> blocked = new LinkedHashSet<>();
        stored.path("blocked").forEach(b -> blocked.add(b.asText()));
        Map<People, Map<String, Long>> people = new EnumMap<>(People.class);
        for (People list : People.values()) people.put(list, list.read(stored));
        return new Choices(stored.path("chatOff").asBoolean(), stored.path("jobsOn").asBoolean(), blocked, people, clock.millis());
    }

    private static String doc(String name) {
        return "social:" + name;
    }
}
