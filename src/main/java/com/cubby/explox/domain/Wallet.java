package com.cubby.explox.domain;

import java.util.EnumMap;
import java.util.Map;

/**
 * What one player owns, and how much they have earned today. Never changes: each step answers a new wallet, so a
 * step can be tried again when two happen at once.
 *
 * @param day the day (UTC, counted from 1970) that {@code earnedToday} is about
 */
public record Wallet(Map<Currency, Purse> purses, long day, Map<Currency, Long> earnedToday) {
    /** Far above anything reachable by playing, and far below where whole numbers stop being exact in a browser. */
    public static final long MAX = 1_000_000_000_000L;

    public record Payment(Wallet left, Purse paid) {}

    public record Earning(Wallet wallet, long accepted) {}

    public static Wallet of(Purse sip, Purse elite) {
        return new Wallet(Map.of(Currency.SIP, sip, Currency.ELITE, elite), 0, Map.of());
    }

    public Purse purse(Currency c) {
        return purses.getOrDefault(c, Purse.EMPTY);
    }

    public Wallet plus(Currency c, Purse money) {
        // Refused, never cut down: money somebody paid for must not disappear.
        Rejected.unless(money.total() <= MAX - purse(c).total(), Reason.CONFLICT, "that wallet is full");
        return with(c, purse(c).plus(money));
    }

    public Payment pay(Currency c, long amount) {
        Rejected.unless(amount >= 0 && amount <= purse(c).total(), Reason.CONFLICT, "not enough " + c.label());
        Purse paid = purse(c).paying(amount);
        return new Payment(with(c, purse(c).minus(paid)), paid);
    }

    /** Adds what the game says was earned, up to {@code perDay}. Playing happens in the game, so this is the limit on lies. */
    public Earning earn(Currency c, long amount, long today, long perDay) {
        Map<Currency, Long> soFar = new EnumMap<>(Currency.class);
        if (day == today) soFar.putAll(earnedToday);
        long before = soFar.getOrDefault(c, 0L);
        long room = Math.min(perDay - before, MAX - purse(c).total());
        long accepted = Math.max(0, Math.min(amount, room));
        soFar.put(c, before + accepted);
        Wallet w = with(c, purse(c).plus(new Purse(accepted, 0)));
        return new Earning(new Wallet(w.purses, today, Map.copyOf(soFar)), accepted);
    }

    private Wallet with(Currency c, Purse p) {
        Map<Currency, Purse> next = new EnumMap<>(Currency.class);
        next.putAll(purses);
        next.put(c, p);
        return new Wallet(Map.copyOf(next), day, earnedToday);
    }
}
