package com.cubby.explox.infra.mongo;

import static com.mongodb.client.model.Filters.eq;

import com.cubby.explox.repository.AnimatorRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import java.util.Optional;
import org.bson.Document;

public final class MongoAnimator implements AnimatorRepository {
    private final MongoCollection<Document> projects;

    public MongoAnimator(MongoCollection<Document> projects) {
        this.projects = projects;
    }

    @Override
    public Optional<JsonNode> find(String name) {
        Document d = projects.find(eq("_id", name)).first();
        return Optional.ofNullable(d).map(x -> x.get("projects")).map(BsonJson::json);
    }

    @Override
    public void save(String name, JsonNode saved, long now) {
        projects.updateOne(eq("_id", name),
                Updates.combine(Updates.set("projects", BsonJson.of(saved)), Updates.set("updatedAt", now)),
                new UpdateOptions().upsert(true));
    }
}
