package com.cubby.explox.domain;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/** Every random code and token the server hands out. */
public final class Codes {
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private final SecureRandom random = new SecureRandom();

    public String six() {
        StringBuilder s = new StringBuilder(6);
        for (int i = 0; i < 6; i++) s.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        return s.toString();
    }

    /** PREFIX-XXXXXX-XXXXXX */
    public String prefixed(String prefix) {
        return prefix + "-" + six() + "-" + six();
    }

    /** An unguessable sign-in token: 256 random bits. */
    public String token() {
        byte[] b = new byte[32];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public String hex(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
