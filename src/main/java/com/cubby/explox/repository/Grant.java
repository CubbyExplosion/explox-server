package com.cubby.explox.repository;

import java.util.List;

public record Grant(long sip, long elite, int discountPct, List<String> items) {
    public static Grant sip(long sip) {
        return new Grant(sip, 0, 0, List.of());
    }
}
