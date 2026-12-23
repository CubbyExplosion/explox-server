package com.cubby.explox.infra.mongo;

import com.cubby.explox.repository.AccountRepository;
import com.cubby.explox.repository.AnimatorRepository;
import com.cubby.explox.repository.ContactRepository;
import com.cubby.explox.repository.EntitlementRepository;
import com.cubby.explox.repository.RaidBossRepository;
import com.cubby.explox.repository.SessionRepository;
import com.cubby.explox.repository.WalletRepository;
import com.cubby.explox.repository.WorldRepository;
import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.bson.Document;
import org.slf4j.LoggerFactory;

/** The database connection, with the same collection names as the Node server. */
public final class MongoStore {
    public record Parts(AccountRepository accounts, EntitlementRepository entitlements,
                        AccountRepository exgunAccounts, AnimatorRepository animator, WorldRepository world,
                        ContactRepository contacts, RaidBossRepository raidBoss, SessionRepository sessions,
                        WalletRepository wallets) {}

    private final MongoClient client;
    private final MongoDatabase db;

    private MongoStore(MongoClient client, MongoDatabase db) {
        this.client = client;
        this.db = db;
    }

    /** Connects. Fails at once if the database cannot be reached. */
    public static MongoStore open(String uri, String name) {
        // Every database call gives up after this long instead of holding a request for ever.
        MongoClient client = MongoClients.create(MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString(uri)).timeout(20, TimeUnit.SECONDS).build());
        Runtime.getRuntime().addShutdownHook(new Thread(client::close));
        return on(client, name);
    }

    public static MongoStore on(MongoClient client, String name) {
        MongoDatabase db = client.getDatabase(name);
        db.runCommand(new Document("ping", 1));
        // The Node server folded its old one-document format into the collections and deleted it.
        if (db.getCollection("state").countDocuments() > 0) {
            LoggerFactory.getLogger(MongoStore.class).warn(
                    "old 'state' collection still has data: run the Node server once to migrate it");
        }
        return new MongoStore(client, db);
    }

    public <T> T repositories(Function<Parts, T> assemble) {
        return assemble.apply(new Parts(new MongoAccounts(db.getCollection("users")),
                new MongoEntitlements(db.getCollection("users")),
                new MongoAccounts(db.getCollection("exgun_users")),
                new MongoAnimator(db.getCollection("animator_projects")),
                new MongoWorld(db.getCollection("world")),
                new MongoContacts(db.getCollection("contact_messages")),
                new MongoRaidBoss(db.getCollection("exworld_boss"), db.getCollection("exworld_boss_dmg")),
                new MongoSessions(db.getCollection("sessions")),
                new MongoWallets(client, db.getCollection("users"), db.getCollection("wallet_ledger"),
                        db.getCollection("world"))));
    }
}
