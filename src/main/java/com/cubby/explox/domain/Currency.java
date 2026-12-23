package com.cubby.explox.domain;

/** The two kinds of money in Explox, by the name used in saves, requests and storage. */
public enum Currency {
    SIP("sip", "S.I.P."), ELITE("elite", "Elite Coins");

    private final String field;
    private final String label;

    Currency(String field, String label) {
        this.field = field;
        this.label = label;
    }

    public String field() {
        return field;
    }

    public String label() {
        return label;
    }

    public static Currency of(String field) {
        for (Currency c : values()) if (c.field.equals(field)) return c;
        throw new Rejected(Reason.INVALID, "unknown currency");
    }
}
