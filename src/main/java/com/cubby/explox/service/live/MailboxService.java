package com.cubby.explox.service.live;

import com.cubby.explox.domain.ChatFilter;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.MailKind;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Messages between games, delivered once. Held in memory only, so never the only record of anything that matters. */
public final class MailboxService {
    private record Letter(ObjectNode content, long at) {}

    private static final int MAX_BOXES = 2_000;
    private static final int MAX_PER_BOX = 200;
    private static final int MAX_CHARS = 8_000;
    private static final long KEEP_MS = Duration.ofDays(2).toMillis();
    /** Mail fields that are words another player reads. */
    private static final List<String> SPOKEN = List.of("text", "prayer", "customDesc");
    private static final String PAY_PAGE = "https://checkout.stripe.com/";

    private final Map<String, Deque<Letter>> boxes = new HashMap<>();
    private final ChatFilter filter;
    private final Clock clock;

    public MailboxService(ChatFilter filter, Clock clock) {
        this.filter = filter;
        this.clock = clock;
    }

    /** The old game's mail, where the sender is whoever the game says. */
    public void sendUnproven(JsonNode body) {
        Rejected.unless(Json.truthy(body.get("to")) && Json.truthy(body.get("from")) && Json.truthy(body.get("type")),
                Reason.INVALID);
        ObjectNode letter = Json.object();
        for (String f : List.of("type", "from", "data")) if (body.has(f)) letter.set(f, body.get(f).deepCopy());
        if (letter.get("data") instanceof ObjectNode fields) {
            for (String f : SPOKEN) {
                if (fields.path(f).isTextual()) fields.put(f, filter.clean(fields.get(f).asText()));
            }
        }
        deliver(Json.text(body, "to"), letter);
    }

    /** @param data what the receiving game needs, already safe to show, or null */
    public void deliver(String to, String kind, String from, JsonNode data) {
        ObjectNode letter = Json.object().put("type", kind).put("from", from);
        if (data != null) letter.set("data", data);
        deliver(to, letter);
    }

    public synchronized JsonNode collect(String name) {
        ArrayNode out = Json.array();
        Deque<Letter> box = name == null ? null : boxes.remove(name);
        if (box != null) box.forEach(l -> {
            if (clock.millis() - l.at() < KEEP_MS) out.add(l.content());
        });
        return out;
    }

    private void deliver(String to, ObjectNode letter) {
        Rejected.unless(!to.isEmpty() && to.length() <= 100 && Json.write(letter).length() <= MAX_CHARS,
                Reason.INVALID);
        // The game shows this mail as a payment button, so anyone could send a child a link to any site.
        Rejected.unless(!Json.text(letter, "type").equals(MailKind.QUOTE)
                || Json.text(letter.get("data"), "url").startsWith(PAY_PAGE), Reason.INVALID);
        put(to, new Letter(letter, clock.millis()));
    }

    private synchronized void put(String to, Letter letter) {
        if (!boxes.containsKey(to) && boxes.size() >= MAX_BOXES) {
            boxes.values().removeIf(q -> clock.millis() - q.getLast().at() >= KEEP_MS);
            Rejected.unless(boxes.size() < MAX_BOXES, Reason.UNAVAILABLE, "busy");
        }
        Deque<Letter> box = boxes.computeIfAbsent(to, k -> new ArrayDeque<>());
        box.add(letter);
        if (box.size() > MAX_PER_BOX) box.removeFirst();
    }
}
