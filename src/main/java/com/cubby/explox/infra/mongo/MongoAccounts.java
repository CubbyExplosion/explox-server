package com.cubby.explox.infra.mongo;

import static com.mongodb.client.model.Filters.eq;

import com.cubby.explox.repository.Account;
import com.cubby.explox.repository.AccountRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Collation;
import com.mongodb.client.model.CollationStrength;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Consumer;
import org.bson.Document;
import org.bson.conversions.Bson;

/** {@code {_id: name, pw, data, saveVersion, signupAt, lastPlayedAt}}: used for Explox and for EXGUN. */
public final class MongoAccounts implements AccountRepository {
    private static final int READ_AT_ONCE = 5;

    private final MongoCollection<Document> users;

    public MongoAccounts(MongoCollection<Document> users) {
        this.users = users;
    }

    @Override
    public Optional<Account> find(String name) {
        return Optional.ofNullable(users.find(eq("_id", name)).first()).map(MongoAccounts::account);
    }

    @Override
    public Optional<String> findName(String name) {
        if (users.find(eq("_id", name)).projection(Projections.include("_id")).first() != null) {
            return Optional.of(name);
        }
        Collation ignoreCase = Collation.builder().locale("en").collationStrength(CollationStrength.SECONDARY).build();
        Document d = users.find(eq("_id", name)).collation(ignoreCase).projection(Projections.include("_id")).first();
        return Optional.ofNullable(d).map(x -> x.getString("_id"));
    }

    @Override
    public Optional<Account> findWithoutSave(String name) {
        return Optional.ofNullable(users.find(eq("_id", name))
                .projection(Projections.include("pw", "saveVersion", "signupAt", "lastPlayedAt")).first()).map(MongoAccounts::account);
    }

    @Override
    public List<String> names() {
        List<String> names = new ArrayList<>();
        users.find().projection(Projections.include("_id")).forEach(d -> names.add(d.get("_id").toString()));
        return names;
    }

    @Override
    public void forEach(Consumer<Account> reader) {
        users.find().projection(Projections.include("data", "saveVersion", "signupAt", "lastPlayedAt")).batchSize(READ_AT_ONCE)
                .forEach(d -> reader.accept(account(d)));
    }

    @Override
    public boolean create(String name, String password, long now) {
        try {
            users.insertOne(new Document("_id", name).append("pw", password).append("data", new Document())
                    .append("signupAt", now).append("lastPlayedAt", now));
            return true;
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY) return false;
            throw e;
        }
    }

    @Override
    public void saveData(String name, JsonNode data, long now) {
        users.updateOne(eq("_id", name), Updates.combine(written(data, now), Updates.setOnInsert("pw", null),
                Updates.setOnInsert("signupAt", now)), new UpdateOptions().upsert(true));
    }

    @Override
    public OptionalLong saveDataIf(String name, JsonNode data, long expected, long now) {
        // Saves from before there were versions have none, which counts as 0.
        Bson unchanged = expected == 0 ? Filters.in("saveVersion", 0L, null) : eq("saveVersion", expected);
        boolean done = users.updateOne(Filters.and(eq("_id", name), unchanged), written(data, now)).getMatchedCount() == 1;
        return done ? OptionalLong.of(expected + 1) : OptionalLong.empty();
    }

    private static Bson written(JsonNode data, long now) {
        return Updates.combine(Updates.set("data", BsonJson.of(data)), Updates.inc("saveVersion", 1L),
                Updates.set("lastPlayedAt", now));
    }

    @Override
    public boolean replacePassword(String name, String expected, String next) {
        return users.updateOne(Filters.and(eq("_id", name), eq("pw", expected)), Updates.set("pw", next)).getMatchedCount() == 1;
    }

    private static Account account(Document d) {
        Object data = d.get("data");
        Long version = BsonJson.asLong(d.get("saveVersion"));
        return new Account(d.get("_id").toString(), d.get("pw") instanceof String pw ? pw : null,
                data == null ? null : BsonJson.json(data), version == null ? 0 : version, BsonJson.asLong(d.get("signupAt")),
                BsonJson.asLong(d.get("lastPlayedAt")));
    }
}
