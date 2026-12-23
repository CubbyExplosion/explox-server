package com.cubby.explox.repository;

import java.util.Optional;

public interface SessionRepository {
    void add(Session session);

    Optional<Session> find(String id);

    void extend(String id, long expiresAt);

    void remove(String id);

    /** Keeps only this account's newest {@code keep} sessions. */
    void trim(String realm, String name, int keep);
}
