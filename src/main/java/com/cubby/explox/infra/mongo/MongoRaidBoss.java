package com.cubby.explox.infra.mongo;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.exists;
import static com.mongodb.client.model.Filters.gt;
import static com.mongodb.client.model.Filters.lt;
import static com.mongodb.client.model.Filters.lte;
import static com.mongodb.client.model.Filters.or;

import com.cubby.explox.repository.RaidBossRepository;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import java.util.ArrayList;
import java.util.List;
import org.bson.Document;

public final class MongoRaidBoss implements RaidBossRepository {
    private static final String ID = "cubby";

    private final MongoCollection<Document> boss;
    private final MongoCollection<Document> scores;

    public MongoRaidBoss(MongoCollection<Document> boss, MongoCollection<Document> scores) {
        this.boss = boss;
        this.scores = scores;
    }

    @Override
    public State load(long fullHp) {
        Document d = boss.find(eq("_id", ID)).first();
        if (d == null) {
            boss.updateOne(eq("_id", ID), Updates.combine(Updates.setOnInsert("hp", fullHp),
                    Updates.setOnInsert("kills", 0)), new UpdateOptions().upsert(true));
            d = boss.find(eq("_id", ID)).first();
        }
        return new State(number(d, "hp"), number(d, "kills"), number(d, "downAt"));
    }

    @Override
    public void reviveIfDue(long now, long delayMs, long fullHp) {
        var due = and(eq("_id", ID), lte("hp", 0), or(exists("downAt", false), lt("downAt", now - delayMs)));
        if (boss.updateOne(due, Updates.set("hp", fullHp)).getModifiedCount() > 0) scores.deleteMany(new Document());
    }

    @Override
    public boolean damage(long amount, long now) {
        Document lower = new Document("$set", new Document("hp",
                new Document("$max", List.of(0, new Document("$subtract", List.of("$hp", amount))))));
        Document down = new Document("$lte", List.of("$hp", 0));
        Document kill = new Document("$set", new Document()
                .append("kills", new Document("$cond", List.of(down,
                        new Document("$add", List.of(new Document("$ifNull", List.of("$kills", 0)), 1)), "$kills")))
                .append("downAt", new Document("$cond", List.of(down, now, "$downAt"))));
        return boss.updateOne(and(eq("_id", ID), gt("hp", 0)), List.of(lower, kill)).getMatchedCount() > 0;
    }

    @Override
    public void addScore(String playerId, String name, long amount, long now) {
        scores.updateOne(eq("_id", playerId), Updates.combine(Updates.inc("dmg", amount), Updates.set("name", name),
                Updates.set("at", now)), new UpdateOptions().upsert(true));
    }

    @Override
    public List<Score> top(int count) {
        List<Score> top = new ArrayList<>();
        scores.find().sort(Sorts.descending("dmg")).limit(count)
                .forEach(d -> top.add(new Score(d.getString("name"), number(d, "dmg"))));
        return top;
    }

    private static long number(Document d, String field) {
        Long v = BsonJson.asLong(d.get(field));
        return v == null ? 0 : v;
    }
}
