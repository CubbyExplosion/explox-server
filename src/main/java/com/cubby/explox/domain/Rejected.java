package com.cubby.explox.domain;

import java.util.Map;

/** A rule said no. {@code error} is what the player may see; {@code extra} adds fields to the answer. */
public final class Rejected extends RuntimeException {
    private final Reason reason;
    private final transient Map<String, Object> extra;

    public Rejected(Reason reason) {
        this(reason, null, Map.of());
    }

    public Rejected(Reason reason, String error) {
        this(reason, error, Map.of());
    }

    public Rejected(Reason reason, String error, Map<String, Object> extra) {
        super(error, null, false, false);
        this.reason = reason;
        this.extra = extra;
    }

    public Reason reason() {
        return reason;
    }

    public String error() {
        return getMessage();
    }

    public Map<String, Object> extra() {
        return extra;
    }

    /** Throws unless the condition holds. */
    public static void unless(boolean ok, Reason reason, String error) {
        if (!ok) throw new Rejected(reason, error);
    }

    public static void unless(boolean ok, Reason reason) {
        if (!ok) throw new Rejected(reason);
    }
}
