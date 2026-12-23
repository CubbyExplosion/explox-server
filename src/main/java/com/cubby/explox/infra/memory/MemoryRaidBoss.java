package com.cubby.explox.infra.memory;

import com.cubby.explox.repository.RaidBossRepository;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MemoryRaidBoss implements RaidBossRepository {
    private State boss;
    private final Map<String, Score> scores = new LinkedHashMap<>();

    @Override
    public synchronized State load(long fullHp) {
        if (boss == null) boss = new State(fullHp, 0, 0);
        return boss;
    }

    @Override
    public synchronized void reviveIfDue(long now, long delayMs, long fullHp) {
        if (boss != null && boss.hp() <= 0 && now - boss.downAt() > delayMs) {
            boss = new State(fullHp, boss.kills(), boss.downAt());
            scores.clear();
        }
    }

    @Override
    public synchronized boolean damage(long amount, long now) {
        if (boss == null || boss.hp() <= 0) return false;
        long hp = Math.max(0, boss.hp() - amount);
        boss = hp == 0 ? new State(0, boss.kills() + 1, now) : new State(hp, boss.kills(), boss.downAt());
        return true;
    }

    @Override
    public synchronized void addScore(String playerId, String name, long amount, long now) {
        scores.merge(playerId, new Score(name, amount), (old, add) -> new Score(name, old.damage() + amount));
    }

    @Override
    public synchronized List<Score> top(int count) {
        return scores.values().stream().sorted(Comparator.comparingLong(Score::damage).reversed()).limit(count).toList();
    }
}
