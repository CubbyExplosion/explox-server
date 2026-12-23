package com.cubby.explox.domain;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/** How much of something each key may still use in the running stretch of time. Thread safe. */
public final class Allowance {
    private record Used(long since, long amount) {}

    private static final int MAX_KEYS = 10_000;

    private final ConcurrentHashMap<String, Used> used = new ConcurrentHashMap<>();
    private final Clock clock;
    private final long most;
    private final long windowMs;

    public Allowance(Clock clock, long most, Duration window) {
        this.clock = clock;
        this.most = most;
        this.windowMs = window.toMillis();
    }

    /** Uses up as much of {@code wanted} as is left, and says how much that was. */
    public long take(String key, long wanted) {
        if (wanted <= 0) return 0;
        long now = clock.millis();
        if (used.size() >= MAX_KEYS) used.values().removeIf(u -> now - u.since() >= windowMs);
        long[] taken = new long[1];
        used.compute(key, (k, old) -> {
            Used u = old == null || now - old.since() >= windowMs ? new Used(now, 0) : old;
            taken[0] = Math.min(wanted, most - u.amount());
            return new Used(u.since(), u.amount() + taken[0]);
        });
        return taken[0];
    }
}
