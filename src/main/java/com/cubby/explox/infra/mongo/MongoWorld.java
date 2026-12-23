package com.cubby.explox.infra.mongo;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.exists;

import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WalletRepository;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.PushOptions;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import org.bson.Document;

/**
 * The world collection: {@code {_id, value}}, the same as the Node server. Updates compare the old value and
 * set the new one, so they are atomic even if two servers run at once.
 */
public final class MongoWorld implements WorldRepository {
    private static final int ATTEMPTS = 100;

    private final MongoCollection<Document> world;
    // Keeps this server's own threads from competing with each other; the database check covers the rest.
    private final ReentrantLock[] locks = new ReentrantLock[64];

    public MongoWorld(MongoCollection<Document> world) {
        this.world = world;
        for (int i = 0; i < locks.length; i++) locks[i] = new ReentrantLock();
    }

    @Override
    public Optional<JsonNode> read(String doc) {
        Document d = world.find(eq("_id", doc)).first();
        return d == null || d.get("value") == null ? Optional.empty() : Optional.of(BsonJson.json(d.get("value")));
    }

    @Override
    public <R> R compute(String doc, String key, Function<JsonNode, Change<R>> update) {
        requireSafe(key);
        ReentrantLock lock = locks[Math.floorMod((doc + '/' + key).hashCode(), locks.length)];
        lock.lock();
        try {
            for (int i = 0; i < ATTEMPTS; i++) {
                Optional<R> done = attempt(doc, key, update);
                if (done != null) return done.orElse(null);
            }
            throw new IllegalStateException("too much contention on " + doc);
        } finally {
            lock.unlock();
        }
    }

    /** Null means somebody else changed the value first. */
    private <R> Optional<R> attempt(String doc, String key, Function<JsonNode, Change<R>> update) {
        Document found = world.find(eq("_id", doc)).first();
        Document holder = found == null || key == null ? found : found.get("value", Document.class);
        String field = key == null ? "value" : key;
        boolean present = holder != null && holder.containsKey(field);
        Object raw = present ? holder.get(field) : null;
        Change<R> change = update.apply(present ? BsonJson.json(raw) : null);
        Optional<R> result = Optional.ofNullable(change.result());
        if (!change.write()) return result;
        Object value = BsonJson.of(change.value());
        if (found == null) {
            if (change.value() == null) return result;
            Object whole = key == null ? value : new Document(key, value);
            return insert(new Document("_id", doc).append("value", whole)) ? result : null;
        }
        String path = key == null ? "value" : "value." + key;
        var unchanged = and(eq("_id", doc), present ? eq(path, raw) : exists(path, false));
        // Without its value a document is only a name, and that may say who wrote to whom.
        if (key == null && change.value() == null) return world.deleteOne(unchanged).getDeletedCount() == 1 ? result : null;
        var write = change.value() == null ? Updates.unset(path) : Updates.set(path, value);
        return world.updateOne(unchanged, write).getMatchedCount() == 1 ? result : null;
    }

    private boolean insert(Document d) {
        try {
            world.insertOne(d);
            return true;
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY) return false;
            throw e;
        }
    }

    @Override
    public void append(String doc, JsonNode item, int max) {
        world.updateOne(eq("_id", doc), Updates.pushEach("value", List.of(BsonJson.of(item)), new PushOptions().slice(-max)),
                new UpdateOptions().upsert(true));
    }

    @Override
    public void remove(String doc, Collection<String> keys) {
        if (keys.isEmpty()) return;
        keys.forEach(MongoWorld::requireSafe);
        world.updateOne(eq("_id", doc), Updates.combine(keys.stream().map(k -> Updates.unset("value." + k)).toList()));
    }

    /** Makes sure the documents exist, which cannot be done safely by two transactions at once. */
    static void prepare(MongoCollection<Document> world, List<WalletRepository.Swap> swaps) {
        for (WalletRepository.Swap s : swaps) {
            requireSafe(s.key());
            if (world.find(eq("_id", s.doc())).projection(Projections.include("_id")).first() != null) continue;
            try {
                world.insertOne(new Document("_id", s.doc()).append("value", new Document()));
            } catch (MongoWriteException e) {
                // Somebody else made it at the same moment.
                if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) throw e;
            }
        }
    }

    /** Changes the entry inside the caller's transaction, or refuses if it is not as expected. */
    static void swap(MongoCollection<Document> world, ClientSession session, WalletRepository.Swap s) {
        Document found = world.find(session, eq("_id", s.doc())).first();
        Document value = found == null ? null : found.get("value", Document.class);
        JsonNode now = value == null || !value.containsKey(s.key()) ? null : BsonJson.json(value.get(s.key()));
        Rejected.unless(Objects.equals(now, s.expected()), Reason.CONFLICT, "somebody else was faster");
        String path = "value." + s.key();
        world.updateOne(session, eq("_id", s.doc()),
                s.next() == null ? Updates.unset(path) : Updates.set(path, BsonJson.of(s.next())));
    }

    private static void requireSafe(String key) {
        if (key != null && (key.isEmpty() || key.indexOf('.') >= 0 || key.startsWith("$"))) {
            throw new IllegalArgumentException("unsafe storage key");
        }
    }
}
