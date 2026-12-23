package com.cubby.explox.infra.mongo;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;

import com.cubby.explox.repository.Session;
import com.cubby.explox.repository.SessionRepository;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.bson.Document;

/** {@code {_id: fingerprint, realm, name, createdAt, expiresAt}}. The database removes expired ones by itself. */
public final class MongoSessions implements SessionRepository {
    private final MongoCollection<Document> sessions;

    public MongoSessions(MongoCollection<Document> sessions) {
        this.sessions = sessions;
        sessions.createIndex(Indexes.ascending("expiresAt"), new IndexOptions().expireAfter(0L, TimeUnit.SECONDS));
        sessions.createIndex(Indexes.ascending("realm", "name"));
    }

    @Override
    public void add(Session s) {
        sessions.insertOne(new Document("_id", s.id()).append("realm", s.realm()).append("name", s.name())
                .append("createdAt", new Date(s.createdAt())).append("expiresAt", new Date(s.expiresAt())));
    }

    @Override
    public Optional<Session> find(String id) {
        return Optional.ofNullable(sessions.find(eq("_id", id)).first()).map(d -> new Session(d.getString("_id"),
                d.getString("realm"), d.getString("name"), d.getDate("createdAt").getTime(),
                d.getDate("expiresAt").getTime()));
    }

    @Override
    public void extend(String id, long expiresAt) {
        sessions.updateOne(eq("_id", id), Updates.set("expiresAt", new Date(expiresAt)));
    }

    @Override
    public void remove(String id) {
        sessions.deleteOne(eq("_id", id));
    }

    @Override
    public void trim(String realm, String name, int keep) {
        List<String> old = new ArrayList<>();
        sessions.find(and(eq("realm", realm), eq("name", name))).sort(Sorts.descending("createdAt")).skip(keep)
                .projection(Projections.include("_id")).forEach(d -> old.add(d.getString("_id")));
        if (!old.isEmpty()) sessions.deleteMany(in("_id", old));
    }
}
