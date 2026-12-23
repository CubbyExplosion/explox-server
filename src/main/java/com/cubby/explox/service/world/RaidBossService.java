package com.cubby.explox.service.world;

import com.cubby.explox.domain.ChatFilter;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.RaidBossRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.util.function.Supplier;

/** The one Exworld boss everybody fights together. */
public final class RaidBossService {
    static final long FULL_HP = 100_000_000;
    static final long RESET_MS = 90_000;
    private static final long MAX_DAMAGE_PER_HIT = 5_000;

    private final RaidBossRepository boss;
    private final ChatFilter filter;
    private final RateLimiter hits;
    private final Clock clock;

    public RaidBossService(RaidBossRepository boss, ChatFilter filter, RateLimiter hits, Clock clock) {
        this.boss = boss;
        this.filter = filter;
        this.hits = hits;
        this.clock = clock;
    }

    public JsonNode state() {
        boss.load(FULL_HP);
        boss.reviveIfDue(clock.millis(), RESET_MS, FULL_HP);
        RaidBossRepository.State s = boss.load(FULL_HP);
        ObjectNode answer = Json.object().put("ok", true).put("hp", Math.max(0, s.hp())).put("max", FULL_HP)
                .put("kills", s.kills());
        ArrayNode top = answer.putArray("top");
        boss.top(5).forEach(t -> top.addObject().put("name", t.name()).put("dmg", t.damage()));
        return answer;
    }

    /** @param body read only after the rate limit has been passed */
    public JsonNode hit(Supplier<JsonNode> body, String client) {
        Rejected.unless(hits.tryAcquire(client), Reason.TOO_MANY, "slow down");
        JsonNode b = body.get();
        String id = Json.text(b, "id").replaceAll("[^A-Za-z0-9]", "");
        id = id.substring(0, Math.min(16, id.length()));
        Rejected.unless(id.length() >= 6, Reason.INVALID);
        long damage = (long) Math.max(0, Math.min(MAX_DAMAGE_PER_HIT, Math.floor(Json.number(b, "dmg", 0))));
        String wanted = Json.text(b, "name").strip();
        String name = filter.clean(wanted.substring(0, Math.min(16, wanted.length())));
        if (name.isEmpty()) name = "Player " + id.substring(0, 4);
        state();
        if (damage > 0 && boss.damage(damage, clock.millis())) boss.addScore(id, name, damage, clock.millis());
        return state();
    }
}
