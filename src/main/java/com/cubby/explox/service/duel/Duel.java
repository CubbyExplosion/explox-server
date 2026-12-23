package com.cubby.explox.service.duel;

/** One fight between two players who both said yes. Guarded by {@link DuelService}. */
final class Duel {
    static final int HEALTH = 100;

    final String one;
    final String other;
    final long startsAt;
    final long endsAt;
    private int healthOfOne = HEALTH;
    private int healthOfOther = HEALTH;

    Duel(String one, String other, long startsAt, long endsAt) {
        this.one = one;
        this.other = other;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
    }

    String rivalOf(String player) {
        return player.equals(one) ? other : one;
    }

    int health(String player) {
        return player.equals(one) ? healthOfOne : healthOfOther;
    }

    /** Takes health away and answers how much there was to take. */
    int hurt(String player, int damage) {
        int taken = Math.min(damage, health(player));
        if (player.equals(one)) healthOfOne -= taken;
        else healthOfOther -= taken;
        return taken;
    }

    /** Who has more health left, or null when that is equal. */
    String ahead() {
        return healthOfOne == healthOfOther ? null : healthOfOne > healthOfOther ? one : other;
    }
}
