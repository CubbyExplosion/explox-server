package com.cubby.explox.service.account;

import com.cubby.explox.domain.Codes;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.domain.Secrets;
import com.cubby.explox.repository.Session;
import com.cubby.explox.repository.SessionRepository;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Who is signed in to one game's accounts. A session ends after 30 days unused, and after 90 days in any case. */
public final class SessionService {
    /** What a game gets once and sends with every request. */
    public record Issued(String token, long expiresAt) {}

    private record Remembered(Session session, long at) {}

    private static final long UNUSED_MS = Duration.ofDays(30).toMillis();
    private static final long LONGEST_MS = Duration.ofDays(90).toMillis();
    private static final long EXTEND_AFTER_MS = Duration.ofDays(1).toMillis();
    private static final int PER_ACCOUNT = 10;
    // Games ask every second, so a session just checked is not looked up again. Signing out forgets it at once.
    private static final long REMEMBER_MS = 30_000;
    private static final int MAX_REMEMBERED = 5_000;

    private final SessionRepository sessions;
    private final String realm;
    private final Codes codes;
    private final Clock clock;
    private final Map<String, Remembered> recent = new ConcurrentHashMap<>();

    public SessionService(SessionRepository sessions, String realm, Codes codes, Clock clock) {
        this.sessions = sessions;
        this.realm = realm;
        this.codes = codes;
        this.clock = clock;
    }

    Issued start(String name) {
        String token = codes.token();
        long now = clock.millis();
        Session s = new Session(Secrets.fingerprint(token), realm, name, now, now + UNUSED_MS);
        sessions.add(s);
        sessions.trim(realm, name, PER_ACCOUNT);
        return new Issued(token, s.expiresAt());
    }

    /** The account a token belongs to, or a refusal. */
    public String require(String token) {
        return find(token).orElseThrow(() -> new Rejected(Reason.NOT_SIGNED_IN, "please sign in")).name();
    }

    public void end(String token) {
        find(token).ifPresent(s -> {
            sessions.remove(s.id());
            recent.remove(s.id());
        });
    }

    /** Signs out every device of an account. */
    public void endAll(String name) {
        sessions.trim(realm, name, 0);
        recent.values().removeIf(r -> r.session().name().equals(name));
    }

    private Optional<Session> find(String token) {
        if (token == null || token.isEmpty() || token.length() > 100) return Optional.empty();
        long now = clock.millis();
        String id = Secrets.fingerprint(token);
        Remembered known = recent.get(id);
        if (known != null && now - known.at() < REMEMBER_MS && now < known.session().expiresAt()) {
            return Optional.of(known.session());
        }
        // The other game's sessions and expired ones the database has not removed yet do not count.
        Optional<Session> found = sessions.find(id).filter(s -> s.realm().equals(realm) && now < s.expiresAt());
        found.ifPresent(s -> remember(extended(s, now), now));
        return found;
    }

    private Session extended(Session s, long now) {
        long until = Math.min(now + UNUSED_MS, s.createdAt() + LONGEST_MS);
        if (until - s.expiresAt() < EXTEND_AFTER_MS) return s;
        sessions.extend(s.id(), until);
        return new Session(s.id(), s.realm(), s.name(), s.createdAt(), until);
    }

    private void remember(Session s, long now) {
        if (recent.size() >= MAX_REMEMBERED) recent.clear();
        recent.put(s.id(), new Remembered(s, now));
    }
}
