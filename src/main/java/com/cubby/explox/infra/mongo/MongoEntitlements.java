package com.cubby.explox.infra.mongo;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.exists;
import static com.mongodb.client.model.Filters.ne;

import com.cubby.explox.repository.EntitlementRepository;
import com.cubby.explox.repository.Grant;
import com.fasterxml.jackson.databind.JsonNode;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.bson.Document;
import org.bson.conversions.Bson;

/** The {@code entitlements} field of a user document. Every change is a single database operation. */
public final class MongoEntitlements implements EntitlementRepository {
    private final MongoCollection<Document> users;

    public MongoEntitlements(MongoCollection<Document> users) {
        this.users = users;
    }

    @Override
    public Optional<JsonNode> entitlementsOf(String name) {
        Document d = users.find(eq("_id", name)).projection(Projections.include("entitlements")).first();
        return Optional.ofNullable(d).map(x -> x.get("entitlements")).map(com.cubby.explox.infra.mongo.BsonJson::json);
    }

    @Override
    public boolean addGrant(String name, Grant grant, String ref, long now) {
        List<Bson> changes = new ArrayList<>();
        changes.add(Updates.push("entitlements.pendingGrants", new Document("sip", grant.sip())
                .append("elite", grant.elite()).append("ts", now).append("claimed", false).append("ref", ref)));
        if (grant.discountPct() > 0) changes.add(Updates.set("entitlements.discountPct", grant.discountPct()));
        if (!grant.items().isEmpty()) {
            changes.add(Updates.addEachToSet("entitlements.unlockedItems", grant.items()));
        }
        Bson notYet = and(eq("_id", name), ne("entitlements.pendingGrants.ref", ref));
        // A duplicate key means the account exists but the filter did not match: granted before, or a race.
        return upsert(notYet, Updates.combine(changes)) || upsert(notYet, Updates.combine(changes));
    }

    @Override
    public void activateRental(String name, String vehicle, String subscriptionId) {
        String path = "entitlements.rentals." + vehicle;
        upsert(and(eq("_id", name), ne(path + ".subscriptionId", subscriptionId)),
                Updates.set(path, rental(true, subscriptionId)));
    }

    @Override
    public void endRental(String name, String vehicle, String subscriptionId) {
        String path = "entitlements.rentals." + vehicle;
        var ended = Updates.set(path, rental(false, subscriptionId));
        if (users.updateOne(and(eq("_id", name), eq(path + ".subscriptionId", subscriptionId)), ended)
                .getMatchedCount() == 0) {
            users.updateOne(and(eq("_id", name), exists(path, false)), ended);
        }
    }

    @Override
    public List<JsonNode> claimPending(String name) {
        Document before = users.findOneAndUpdate(
                and(eq("_id", name), eq("entitlements.pendingGrants.claimed", false)),
                Updates.set("entitlements.pendingGrants.$[g].claimed", true),
                new FindOneAndUpdateOptions().arrayFilters(List.of(eq("g.claimed", false)))
                        .returnDocument(ReturnDocument.BEFORE));
        List<JsonNode> claimed = new ArrayList<>();
        if (before == null) return claimed;
        for (Document g : before.get("entitlements", Document.class).getList("pendingGrants", Document.class)) {
            if (Boolean.FALSE.equals(g.get("claimed"))) claimed.add(com.cubby.explox.infra.mongo.BsonJson.json(g));
        }
        return claimed;
    }

    private static Document rental(boolean active, String subscriptionId) {
        return new Document("active", active).append("subscriptionId", subscriptionId);
    }

    private boolean upsert(Bson filter, Bson update) {
        try {
            users.updateOne(filter, update, new UpdateOptions().upsert(true));
            return true;
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY) return false;
            throw e;
        }
    }
}
