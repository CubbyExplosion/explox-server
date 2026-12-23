package com.cubby.explox.domain;

/** A strong, slow, salted password hash. Hashes describe themselves, so settings can be raised later. */
public interface PasswordHasher {
    String hash(String password);

    boolean matches(String hash, String password);

    /** Whether a stored value was made by this hasher. */
    boolean made(String stored);
}
