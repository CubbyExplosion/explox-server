package com.cubby.explox.domain;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

/** Client text that becomes a stored field name must not be able to reach other fields. */
public final class Keys {
    private Keys() {}

    public static String storageKey(String key) {
        Rejected.unless(!key.isEmpty() && key.length() <= 100 && key.indexOf('.') < 0 && key.charAt(0) != '$'
                && key.indexOf('\0') < 0, Reason.INVALID);
        return key;
    }

    /** A safe key for an account name, which may contain any character. */
    public static String ofName(String name) {
        return HexFormat.of().formatHex(name.getBytes(StandardCharsets.UTF_8));
    }
}
