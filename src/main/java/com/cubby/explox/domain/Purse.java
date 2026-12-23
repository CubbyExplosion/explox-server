package com.cubby.explox.domain;

/** An amount of one currency, with what was bought for real money kept apart from what was earned by playing. */
public record Purse(long earned, long bought) {
    public static final Purse EMPTY = new Purse(0, 0);

    public Purse {
        if (earned < 0 || bought < 0) throw new IllegalArgumentException("money below zero");
    }

    public long total() {
        return earned + bought;
    }

    public Purse plus(Purse other) {
        return new Purse(Math.addExact(earned, other.earned), Math.addExact(bought, other.bought));
    }

    /** The part that pays for {@code amount}: earned money goes first, bought money last. */
    public Purse paying(long amount) {
        long fromEarned = Math.min(earned, amount);
        return new Purse(fromEarned, amount - fromEarned);
    }

    public Purse minus(Purse part) {
        return new Purse(earned - part.earned, bought - part.bought);
    }
}
