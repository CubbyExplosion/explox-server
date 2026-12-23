package com.cubby.explox.domain;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;

/** A sliding window per key: at most {@code max} in {@code window}, at least {@code gap} apart. Thread safe. */
public final class RateLimiter {
    private static final int MAX_KEYS = 10_000;
    private final ConcurrentHashMap<String, ArrayDeque<Long>> hits = new ConcurrentHashMap<>();
    private final Clock clock;
    private final int max;
    private final long windowMs;
    private final long gapMs;

    public RateLimiter(Clock clock, int max, Duration window) {
        this(clock, max, window, Duration.ZERO);
    }

    public RateLimiter(Clock clock, int max, Duration window, Duration gap) {
        this.clock = clock;
        this.max = max;
        this.windowMs = window.toMillis();
        this.gapMs = gap.toMillis();
    }

    /** Counts this attempt and says yes, or says no and counts nothing. */
    public boolean tryAcquire(String key) {
        return decide(key, true);
    }

    /** Whether the next attempt would be allowed, without counting it. */
    public boolean allows(String key) {
        return decide(key, false);
    }

    /** Takes back the newest counted attempt, for limits on failures only. */
    public void giveBack(String key) {
        hits.computeIfPresent(key, (k, q) -> {
            q.pollLast();
            return q.isEmpty() ? null : q;
        });
    }

    private boolean decide(String key, boolean record) {
        long now = clock.millis();
        if (hits.size() >= MAX_KEYS) evict(now);
        boolean[] ok = new boolean[1];
        hits.compute(key, (k, list) -> {
            ArrayDeque<Long> q = list == null ? new ArrayDeque<>() : list;
            while (!q.isEmpty() && now - q.peekFirst() >= windowMs) q.pollFirst();
            ok[0] = q.size() < max && (q.isEmpty() || now - q.peekLast() >= gapMs);
            if (ok[0] && record) q.addLast(now);
            return q.isEmpty() ? null : q;
        });
        return ok[0];
    }

    // Drops finished windows first; only a flood of live keys makes it drop others.
    private void evict(long now) {
        for (String k : hits.keySet()) {
            hits.computeIfPresent(k, (key, q) -> now - q.peekLast() >= windowMs ? null : q);
        }
        var it = hits.keySet().iterator();
        while (hits.size() >= MAX_KEYS && it.hasNext()) {
            it.next();
            it.remove();
        }
    }
}
