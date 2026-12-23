package com.cubby.explox.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Timing-safe comparison of secrets. An empty expected secret never matches anything. */
public final class Secrets {
    private Secrets() {}

    public static boolean matches(String expected, String given) {
        if (expected == null || expected.isEmpty() || given == null) return false;
        return MessageDigest.isEqual(sha256(expected), sha256(given));
    }

    /** For keeping a random token without being able to read it back. Too fast for passwords. */
    public static String fingerprint(String token) {
        return HexFormat.of().formatHex(sha256(token));
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
