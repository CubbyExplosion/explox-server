package com.cubby.explox.service.live;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Short-lived entries (who is here now). They expire by themselves; nothing is saved. Thread safe. */
final class LiveBoard<T> {
    private record Entry<T>(T value, long seen) {}

    private final Map<String, Entry<T>> entries = new LinkedHashMap<>();
    private final Clock clock;
    private final long timeoutMs;
    private final int capacity;

    LiveBoard(Clock clock, Duration timeout, int capacity) {
        this.clock = clock;
        this.timeoutMs = timeout.toMillis();
        this.capacity = capacity;
    }

    /** False when the board is full of other live entries. */
    synchronized boolean put(String key, T value) {
        if (!entries.containsKey(key) && entries.size() >= capacity) prune();
        if (!entries.containsKey(key) && entries.size() >= capacity) return false;
        entries.put(key, new Entry<>(value, clock.millis()));
        return true;
    }

    synchronized List<Map.Entry<String, T>> live() {
        prune();
        List<Map.Entry<String, T>> out = new ArrayList<>();
        entries.forEach((k, e) -> out.add(Map.entry(k, e.value())));
        return out;
    }

    private void prune() {
        long now = clock.millis();
        entries.values().removeIf(e -> now - e.seen() > timeoutMs);
    }
}
