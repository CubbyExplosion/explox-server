package com.cubby.explox.repository;

import java.util.List;

/** The one shared Exworld boss and who has damaged him. */
public interface RaidBossRepository {
    record State(long hp, long kills, long downAt) {}

    record Score(String name, long damage) {}

    /** Creates a boss at full health if there is none. */
    State load(long fullHp);

    /** If he has been down for longer than {@code delayMs}, restores him and clears the scores, as one step. */
    void reviveIfDue(long now, long delayMs, long fullHp);

    /** False if he was already down. The hit that takes him to zero records the kill in the same step. */
    boolean damage(long amount, long now);

    void addScore(String playerId, String name, long amount, long now);

    List<Score> top(int count);
}
