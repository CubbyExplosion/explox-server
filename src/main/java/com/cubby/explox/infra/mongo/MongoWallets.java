package com.cubby.explox.infra.mongo;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.exists;

import com.cubby.explox.domain.Currency;
import com.cubby.explox.domain.Purse;
import com.cubby.explox.domain.Wallet;
import com.cubby.explox.repository.WalletRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadConcern;
import com.mongodb.TransactionOptions;
import com.mongodb.WriteConcern;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import java.util.ArrayList;
import java.util.Date;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.bson.Document;

/**
 * The {@code wallet} field of a user document, and {@code wallet_ledger}, where the id makes a repeat impossible.
 * Changes run in transactions, which the database retries when two touch the same wallet. They need a replica set,
 * as every Atlas database is.
 */
public final class MongoWallets implements WalletRepository {
    private static final TransactionOptions ALL_OR_NOTHING = TransactionOptions.builder()
            .readConcern(ReadConcern.SNAPSHOT).writeConcern(WriteConcern.MAJORITY).build();

    private final MongoClient client;
    private final MongoCollection<Document> users;
    private final MongoCollection<Document> ledger;
    private final MongoCollection<Document> world;

    public MongoWallets(MongoClient client, MongoCollection<Document> users, MongoCollection<Document> ledger,
                        MongoCollection<Document> world) {
        this.client = client;
        this.users = users;
        this.ledger = ledger;
        this.world = world;
        ledger.createIndex(Indexes.ascending("expiresAt"), new IndexOptions().expireAfter(0L, TimeUnit.SECONDS));
    }

    @Override
    public Optional<Wallet> find(String name) {
        return Optional.ofNullable(users.find(eq("_id", name)).projection(Projections.include("wallet")).first())
                .map(d -> d.get("wallet", Document.class)).map(MongoWallets::wallet);
    }

    @Override
    public void open(String name, Wallet opening) {
        users.updateOne(and(eq("_id", name), exists("wallet", false)), Updates.set("wallet", document(opening)));
    }

    @Override
    public Optional<Posted> posted(String id) {
        return Optional.ofNullable(ledger.find(eq("_id", id)).first()).map(MongoWallets::repeated);
    }

    @Override
    public Posted post(Entry entry, List<Swap> swaps, Function<List<Wallet>, Outcome> rule) {
        MongoWorld.prepare(world, swaps);
        try {
            return transaction(session -> {
                Document before = ledger.find(session, eq("_id", entry.id())).first();
                if (before != null) return repeated(before);
                List<Wallet> wallets = new ArrayList<>();
                for (String name : entry.accounts()) wallets.add(wallet(user(session, name).get("wallet", Document.class)));
                Outcome outcome = rule.apply(wallets);
                for (Swap s : swaps) MongoWorld.swap(world, session, s);
                for (int i = 0; i < entry.accounts().size(); i++) {
                    users.updateOne(session, eq("_id", entry.accounts().get(i)),
                            Updates.set("wallet", document(outcome.wallets().get(i))));
                }
                ledger.insertOne(session, new Document("_id", entry.id()).append("kind", entry.kind())
                        .append("accounts", entry.accounts()).append("request", BsonJson.of(entry.request()))
                        .append("answer", BsonJson.of(outcome.answer())).append("at", new Date(entry.at()))
                        .append("expiresAt", entry.expiresAt() == null ? null : new Date(entry.expiresAt())));
                return new Posted(false, entry.request(), outcome.answer());
            });
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) throw e;
            // The same id arrived twice at once and the other one was first.
            return repeated(ledger.find(eq("_id", entry.id())).first());
        }
    }

    @Override
    public List<JsonNode> claimGrants(String name, BiFunction<Wallet, JsonNode, Wallet> credit) {
        return transaction(session -> {
            Document user = user(session, name);
            Wallet wallet = wallet(user.get("wallet", Document.class));
            List<JsonNode> claimed = new ArrayList<>();
            Document entitlements = user.get("entitlements", new Document());
            for (Document g : entitlements.getList("pendingGrants", Document.class, List.of())) {
                if (Boolean.TRUE.equals(g.get("claimed"))) continue;
                JsonNode grant = BsonJson.json(g);
                wallet = credit.apply(wallet, grant);
                claimed.add(grant);
            }
            if (!claimed.isEmpty()) {
                users.updateOne(session, eq("_id", name), Updates.combine(Updates.set("wallet", document(wallet)),
                        Updates.set("entitlements.pendingGrants.$[g].claimed", true)),
                        new UpdateOptions().arrayFilters(List.of(new Document("g.claimed", new Document("$ne", true)))));
            }
            return claimed;
        });
    }

    private <T> T transaction(Function<ClientSession, T> work) {
        try (ClientSession session = client.startSession()) {
            return session.withTransaction(() -> work.apply(session), ALL_OR_NOTHING);
        }
    }

    private Document user(ClientSession session, String name) {
        Document d = users.find(session, eq("_id", name))
                .projection(Projections.include("wallet", "entitlements.pendingGrants")).first();
        if (d == null || d.get("wallet") == null) throw new IllegalStateException("no wallet");
        return d;
    }

    private static Posted repeated(Document d) {
        return new Posted(true, BsonJson.json(d.get("request")), BsonJson.json(d.get("answer")));
    }

    private static Document document(Wallet w) {
        Document d = new Document();
        for (Currency c : Currency.values()) {
            d.append(c.field(), new Document("earned", w.purse(c).earned()).append("bought", w.purse(c).bought())
                    .append("today", w.earnedToday().getOrDefault(c, 0L)));
        }
        return d.append("day", w.day());
    }

    private static Wallet wallet(Document d) {
        Map<Currency, Purse> purses = new EnumMap<>(Currency.class);
        Map<Currency, Long> today = new EnumMap<>(Currency.class);
        for (Currency c : Currency.values()) {
            Document p = d.get(c.field(), new Document());
            purses.put(c, new Purse(whole(p, "earned"), whole(p, "bought")));
            today.put(c, whole(p, "today"));
        }
        return new Wallet(purses, whole(d, "day"), today);
    }

    private static long whole(Document d, String field) {
        Long v = BsonJson.asLong(d.get(field));
        return v == null ? 0 : v;
    }
}
