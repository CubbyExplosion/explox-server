package com.cubby.explox.service.duel;

import com.cubby.explox.domain.Allowance;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.MailKind;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.service.live.MailboxService;
import com.cubby.explox.service.social.SocialService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Friendly fights. Playing happens in the games, so the server cannot see whether a blow landed, but it keeps both
 * players' health and the time, and lets nobody strike harder or faster than anybody else may. The rival hears of
 * everything by letter, as the games always did. Held in memory: a duel lasts three minutes at most.
 */
public final class DuelService {
    /**
     * @param blows  how often one player's blows count
     * @param damage how much all of one player's blows together may do in a short while
     */
    public record Limits(RateLimiter challenges, RateLimiter blows, Allowance damage) {}

    private record Question(String to, long at) {}

    /** @param won null when nobody did */
    private record Result(String rival, Boolean won, long at) {}

    private static final Logger LOG = LoggerFactory.getLogger(DuelService.class);
    private static final int MOST_PER_BLOW = 20;
    private static final long QUESTION_MS = 45_000;
    /** The answer takes a moment to reach the other player, who must not be struck before that. */
    private static final long GET_READY_MS = 3_000;
    private static final long LONGEST_MS = 180_000;
    private static final long RESULT_MS = 60_000;
    /** How far a blow may say it came from; the games push the player who was struck away from there. */
    private static final double EDGE = 20_000;

    private final Map<String, Question> questions = new HashMap<>();
    /** Each duel is here twice, under both names. */
    private final Map<String, Duel> duels = new HashMap<>();
    private final Map<String, Result> results = new HashMap<>();
    private final SocialService social;
    private final MailboxService mail;
    private final Limits limits;
    private final Clock clock;

    public DuelService(SocialService social, MailboxService mail, Limits limits, Clock clock) {
        this.social = social;
        this.mail = mail;
        this.limits = limits;
        this.clock = clock;
    }

    /** The same moves as the letters of the games that know no other way. */
    public void move(String player, String to, String kind, JsonNode data) {
        social.requireReachable(player, to);
        switch (kind) {
            case MailKind.DUEL_CHALLENGE -> challenge(player, to);
            case MailKind.DUEL_ACCEPT -> answer(player, to, true);
            case MailKind.DUEL_DECLINE -> answer(player, to, false);
            case MailKind.DUEL_HIT -> strike(player, to, data);
            case MailKind.DUEL_END -> giveUp(player, to);
            default -> throw new IllegalArgumentException(kind);
        }
    }

    public JsonNode challenge(String player, String to) {
        Rejected.unless(!player.equals(to), Reason.INVALID, "that is you");
        Rejected.unless(limits.challenges().tryAcquire(player), Reason.TOO_MANY, "slow_down");
        social.requireReachable(player, to);
        synchronized (this) {
            requireFree(player, to);
            forgetOld();
            mail.deliver(to, MailKind.DUEL_CHALLENGE, player, null);
            questions.put(player, new Question(to, clock.millis()));
            return state(player);
        }
    }

    public JsonNode answer(String player, String challenger, boolean yes) {
        social.requireReachable(player, challenger);
        synchronized (this) {
            Question asked = questions.get(challenger);
            Rejected.unless(asked != null && asked.to().equals(player) && fresh(asked), Reason.CONFLICT,
                    "that question has run out");
            if (yes) {
                requireFree(player, challenger);
                long starts = clock.millis() + GET_READY_MS;
                Duel duel = new Duel(challenger, player, starts, starts + LONGEST_MS);
                duels.put(player, duel);
                duels.put(challenger, duel);
                questions.remove(player);
            }
            questions.remove(challenger);
            tell(challenger, yes ? MailKind.DUEL_ACCEPT : MailKind.DUEL_DECLINE, player, null);
            return state(player);
        }
    }

    public JsonNode hit(String player, JsonNode blow) {
        return strike(player, null, blow);
    }

    public JsonNode giveUp(String player) {
        return giveUp(player, null);
    }

    public synchronized JsonNode state(String player) {
        Duel duel = settle(player);
        Question asked = questions.get(player);
        boolean asking = asked != null && fresh(asked);
        ObjectNode answer = Json.object().put("ok", true)
                .put("state", duel != null ? "fighting" : asking ? "asking" : "none");
        if (duel != null) {
            String rival = duel.rivalOf(player);
            answer.put("rival", rival).put("health", duel.health(player)).put("rivalHealth", duel.health(rival))
                    .put("startsAt", duel.startsAt).put("endsAt", duel.endsAt);
        } else if (asking) {
            answer.put("rival", asked.to());
        }
        ArrayNode askedBy = answer.putArray("askedBy");
        questions.forEach((from, q) -> {
            if (q.to().equals(player) && fresh(q) && !social.apart(player, from)) askedBy.add(from);
        });
        Result last = results.get(player);
        if (last != null && clock.millis() - last.at() < RESULT_MS) {
            answer.putObject("last").put("rival", last.rival()).put("won", last.won());
        }
        return answer;
    }

    /** Ends the player's duel if its time is up or the two are kept apart now. Answers the duel that goes on, or null. */
    public synchronized Duel settle(String player) {
        Duel duel = duels.get(player);
        if (duel == null) return null;
        if (social.apart(duel.one, duel.other)) {
            // Looks as if the other had walked away.
            finish(duel, null);
            return null;
        }
        if (clock.millis() < duel.endsAt) return duel;
        finish(duel, duel.ahead());
        tellBoth(duel, duel.ahead());
        return null;
    }

    private synchronized JsonNode strike(String player, String at, JsonNode blow) {
        Duel duel = settle(player);
        Rejected.unless(duel != null && (at == null || at.equals(duel.rivalOf(player))), Reason.CONFLICT,
                "there is no duel");
        double damage = Json.number(blow, "damage", -1);
        Rejected.unless(damage >= 0, Reason.INVALID, "bad damage");
        String rival = duel.rivalOf(player);
        int counted = 0;
        if (damage >= 1 && clock.millis() >= duel.startsAt && limits.blows().tryAcquire(player)) {
            int most = (int) Math.min(damage, MOST_PER_BLOW);
            counted = duel.hurt(rival, (int) limits.damage().take(player, most));
        }
        if (counted > 0) tell(rival, MailKind.DUEL_HIT, player, felt(blow, counted, duel.health(rival)));
        if (duel.health(rival) == 0) {
            finish(duel, player);
            tellBoth(duel, player);
        }
        return ((ObjectNode) state(player)).put("counted", counted);
    }

    /** Whoever gives up loses, but only to somebody who struck them. */
    private synchronized JsonNode giveUp(String player, String to) {
        Duel duel = settle(player);
        if (duel != null && (to == null || to.equals(duel.rivalOf(player)))) {
            String rival = duel.rivalOf(player);
            String winner = duel.health(player) < Duel.HEALTH ? rival : null;
            finish(duel, winner);
            tell(rival, MailKind.DUEL_END, player, outcome(rival, winner));
        } else if (duel == null) {
            questions.remove(player);
        }
        return state(player);
    }

    private void requireFree(String player, String other) {
        Rejected.unless(settle(player) == null, Reason.CONFLICT, "you are already in a duel");
        Rejected.unless(settle(other) == null, Reason.CONFLICT, "that player is already in a duel");
    }

    private void finish(Duel duel, String winner) {
        for (String player : List.of(duel.one, duel.other)) {
            duels.remove(player);
            results.put(player, new Result(duel.rivalOf(player), winner == null ? null : winner.equals(player),
                    clock.millis()));
        }
    }

    private void tellBoth(Duel duel, String winner) {
        for (String player : List.of(duel.one, duel.other)) {
            tell(player, MailKind.DUEL_END, duel.rivalOf(player), outcome(player, winner));
        }
    }

    private static ObjectNode outcome(String player, String winner) {
        ObjectNode data = Json.object().put("won", winner == null ? null : winner.equals(player));
        // The browser game's word for it.
        return player.equals(winner) ? data.put("result", "you_won") : data;
    }

    private static ObjectNode felt(JsonNode blow, int counted, int health) {
        ObjectNode data = Json.object().put("damage", counted).put("health", health);
        for (String f : List.of("fromX", "fromZ")) data.set(f, within(blow, f, -EDGE, EDGE));
        data.set("power", within(blow, "power", 0, 1));
        return data;
    }

    private static JsonNode within(JsonNode blow, String field, double low, double high) {
        return Json.num(Math.max(low, Math.min(high, Json.number(blow, field, 0))));
    }

    private void tell(String to, String kind, String from, JsonNode data) {
        try {
            mail.deliver(to, kind, from, data);
        } catch (Rejected full) {
            // The duel itself is right, and the other game can ask for its state.
            LOG.warn("a duel's letter could not be delivered: {}", full.error());
        }
    }

    private boolean fresh(Question q) {
        return clock.millis() - q.at() < QUESTION_MS;
    }

    // Duels nobody asks about any more, because both games were closed, must not stay for ever.
    private void forgetOld() {
        long now = clock.millis();
        questions.values().removeIf(q -> !fresh(q));
        results.values().removeIf(r -> now - r.at() >= RESULT_MS);
        duels.values().removeIf(d -> now - d.endsAt >= RESULT_MS);
    }
}
