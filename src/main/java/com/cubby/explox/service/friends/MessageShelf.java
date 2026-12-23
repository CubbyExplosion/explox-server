package com.cubby.explox.service.friends;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Keys;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * Where the messages of each two friends lie. Children's words are not kept longer than they are of use: so many for
 * each two, so many days, and {@link #sweep} really throws the old ones away.
 */
final class MessageShelf {
    static final int KEPT = 50;
    static final Duration KEEP = Duration.ofDays(14);
    /** How many pairs of friends may have messages. The longest silent ones go first. */
    static final int MOST_TALKS = 10_000;
    /** Each talk with the day of its newest message, so that old ones are found without looking at all. */
    private static final String INDEX = "talks";
    private static final long DAY_MS = Duration.ofDays(1).toMillis();
    private static final int MOST_NOTED = 20_000;

    private final WorldRepository world;
    private final Clock clock;
    private final ConcurrentHashMap<String, Long> noted = new ConcurrentHashMap<>();

    MessageShelf(WorldRepository world, Clock clock) {
        this.world = world;
        this.clock = clock;
    }

    void add(String one, String other, ObjectNode message) {
        String talk = talk(one, other);
        // First the index: a talk it does not know would never be thrown away.
        note(talk);
        world.append(doc(talk), message, KEPT);
    }

    /** Oldest first. */
    List<JsonNode> all(String one, String other) {
        return world.read(doc(talk(one, other))).map(this::notTooOld).orElseGet(List::of);
    }

    /** Changes the message with that id, if it is still there. */
    void change(String one, String other, String id, Consumer<ObjectNode> edit) {
        world.compute(doc(talk(one, other)), null, old -> {
            if (old == null) return Change.keep(null);
            ArrayNode next = old.deepCopy();
            next.forEach(m -> {
                if (m.path("id").asText().equals(id)) edit.accept((ObjectNode) m);
            });
            return Change.put(next, null);
        });
    }

    void remove(String one, String other, String id) {
        keepOnly(talk(one, other), all -> all.stream().filter(m -> !m.path("id").asText().equals(id)).toList());
    }

    void sweep() {
        List<Map.Entry<String, JsonNode>> talks = world.read(INDEX).orElseGet(Json::object).properties().stream()
                .sorted(Comparator.comparingLong(e -> e.getValue().asLong())).toList();
        int surplus = talks.size() - MOST_TALKS;
        long oldest = day() - KEEP.toDays();
        for (int i = 0; i < talks.size(); i++) {
            String talk = talks.get(i).getKey();
            JsonNode lastDay = talks.get(i).getValue();
            boolean over = i < surplus;
            keepOnly(talk, all -> over ? List.of() : all);
            if (over || lastDay.asLong() < oldest) {
                // Somebody may have written in this very moment. Then the day is another one and stays.
                world.compute(INDEX, talk, now -> now != null && now.asLong() == lastDay.asLong()
                        ? Change.remove(null) : Change.keep(null));
                noted.remove(talk);
            }
        }
    }

    private void keepOnly(String talk, UnaryOperator<List<JsonNode>> which) {
        world.compute(doc(talk), null, old -> {
            if (old == null) return Change.keep(null);
            ArrayNode next = Json.array().addAll(which.apply(notTooOld(old)));
            if (next.isEmpty()) return Change.remove(null);
            return next.size() == old.size() ? Change.keep(null) : Change.put(next, null);
        });
    }

    private List<JsonNode> notTooOld(JsonNode all) {
        long since = clock.millis() - KEEP.toMillis();
        return all.valueStream().filter(m -> m.path("ts").asLong() > since).toList();
    }

    private void note(String talk) {
        long today = day();
        Long known = noted.get(talk);
        if (known != null && known == today) return;
        world.compute(INDEX, talk, old -> Change.put(Json.num(today), null));
        if (noted.size() >= MOST_NOTED) noted.clear();
        noted.put(talk, today);
    }

    private long day() {
        return clock.millis() / DAY_MS;
    }

    private static String doc(String talk) {
        return "talk:" + talk;
    }

    private static String talk(String one, String other) {
        String a = Keys.ofName(one);
        String b = Keys.ofName(other);
        return a.compareTo(b) < 0 ? a + "-" + b : b + "-" + a;
    }
}
