package com.cubby.explox.infra.memory;

import com.cubby.explox.repository.Session;
import com.cubby.explox.repository.SessionRepository;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public final class MemorySessions implements SessionRepository {
    private final Map<String, Session> sessions = new HashMap<>();

    @Override
    public synchronized void add(Session session) {
        sessions.put(session.id(), session);
    }

    @Override
    public synchronized Optional<Session> find(String id) {
        return Optional.ofNullable(sessions.get(id));
    }

    @Override
    public synchronized void extend(String id, long expiresAt) {
        sessions.computeIfPresent(id, (k, s) -> new Session(k, s.realm(), s.name(), s.createdAt(), expiresAt));
    }

    @Override
    public synchronized void remove(String id) {
        sessions.remove(id);
    }

    @Override
    public synchronized void trim(String realm, String name, int keep) {
        sessions.values().stream().filter(s -> s.realm().equals(realm) && s.name().equals(name))
                .sorted(Comparator.comparingLong(Session::createdAt).reversed()).skip(keep).toList()
                .forEach(s -> sessions.remove(s.id()));
    }
}
