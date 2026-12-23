package com.cubby.explox.service.shop;

import java.time.Clock;
import java.time.LocalDate;
import java.time.Month;
import java.time.ZoneOffset;

/** The Christmas packs are only for sale from 1 December to 6 January (UTC). */
final class Season {
    private Season() {}

    static boolean christmas(Clock clock) {
        LocalDate d = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        return d.getMonth() == Month.DECEMBER || d.getMonth() == Month.JANUARY && d.getDayOfMonth() <= 6;
    }
}
