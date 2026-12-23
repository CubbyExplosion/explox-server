package com.cubby.explox.service.ai;

import com.cubby.explox.domain.Json;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WorldRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * How many paid AI calls one feature may make per day, for everybody together. Stored, so a server that sleeps
 * and wakes cannot start the count again.
 */
public final class DailyQuota {
    private final WorldRepository world;
    private final Clock clock;
    private final String feature;
    private final int limit;

    public DailyQuota(WorldRepository world, Clock clock, String feature, int limit) {
        this.world = world;
        this.clock = clock;
        this.feature = feature;
        this.limit = limit;
    }

    /** Takes one of today's places, or says there are none left. */
    public boolean take() {
        String today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).toString();
        return world.compute("ai_usage", feature, old -> {
            int used = old != null && old.path("day").asText().equals(today) ? old.path("n").asInt() : 0;
            return used >= limit ? Change.keep(false)
                    : Change.put(Json.object().put("day", today).put("n", used + 1), true);
        });
    }
}
