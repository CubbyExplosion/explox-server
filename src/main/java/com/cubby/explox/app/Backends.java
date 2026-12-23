package com.cubby.explox.app;

import com.cubby.explox.gateway.ChatModelGateway;
import com.cubby.explox.gateway.ImageGateway;
import com.cubby.explox.gateway.ModerationGateway;
import com.cubby.explox.gateway.PaymentGateway;
import com.cubby.explox.infra.ai.Anthropic;
import com.cubby.explox.infra.ai.OpenAi;
import com.cubby.explox.infra.ai.Pollinations;
import com.cubby.explox.infra.memory.MemoryAccounts;
import com.cubby.explox.infra.memory.MemoryAnimator;
import com.cubby.explox.infra.memory.MemoryContacts;
import com.cubby.explox.infra.memory.MemoryRaidBoss;
import com.cubby.explox.infra.memory.MemorySessions;
import com.cubby.explox.infra.memory.MemoryWallets;
import com.cubby.explox.infra.memory.MemoryWorld;
import com.cubby.explox.infra.mongo.MongoStore;
import com.cubby.explox.infra.stripe.StripePayments;
import com.cubby.explox.repository.AccountRepository;
import com.cubby.explox.repository.AnimatorRepository;
import com.cubby.explox.repository.ContactRepository;
import com.cubby.explox.repository.EntitlementRepository;
import com.cubby.explox.repository.RaidBossRepository;
import com.cubby.explox.repository.SessionRepository;
import com.cubby.explox.repository.WalletRepository;
import com.cubby.explox.repository.WorldRepository;
import java.util.Optional;

/** The things behind the interfaces: where data is kept and which outside services exist. */
public record Backends(Repositories data, Gateways outside) {

    public record Repositories(AccountRepository accounts, EntitlementRepository entitlements,
                               AccountRepository exgunAccounts, AnimatorRepository animator, WorldRepository world,
                               ContactRepository contacts, RaidBossRepository raidBoss, SessionRepository sessions,
                               WalletRepository wallets) {

        public static Repositories inMemory() {
            MemoryAccounts accounts = new MemoryAccounts();
            MemoryWorld world = new MemoryWorld();
            return new Repositories(accounts, accounts, new MemoryAccounts(), new MemoryAnimator(), world,
                    new MemoryContacts(), new MemoryRaidBoss(), new MemorySessions(), new MemoryWallets(accounts, world));
        }
    }

    /** An absent gateway switches its features off. */
    public record Gateways(Optional<PaymentGateway> exploxPayments, Optional<PaymentGateway> exworldPayments,
                           Optional<ModerationGateway> moderation, Optional<ChatModelGateway> suinChat,
                           Optional<ImageGateway> suinImages, Optional<ChatModelGateway> tutor) {

        public static Gateways from(Config config) {
            Optional<PaymentGateway> explox = payments(config.stripeKey(), config.stripeWebhookSecret());
            // Exworld can use its own key, for example a test key.
            Optional<PaymentGateway> exworld = config.exworldStripeKey().isEmpty() ? explox
                    : payments(config.exworldStripeKey(), "");
            Config.Ai ai = config.ai();
            Optional<OpenAi> openAi = ai.openAiKey().isEmpty() ? Optional.empty()
                    : Optional.of(new OpenAi(OpenAi.BASE, ai.openAiKey(), ai.chatModel(), ai.imageModel()));
            Optional<ImageGateway> images = openAi.map(o -> ai.imageSource().equals("free")
                    ? new Pollinations(Pollinations.BASE) : o);
            Optional<ChatModelGateway> tutor = ai.tutorOn() && !ai.tutorKey().isEmpty()
                    ? Optional.of(new Anthropic(Anthropic.BASE, ai.tutorKey(), ai.tutorModel())) : Optional.empty();
            return new Gateways(explox, exworld, openAi.map(o -> o), openAi.map(o -> o), images, tutor);
        }

        private static Optional<PaymentGateway> payments(String key, String webhookSecret) {
            return key.isEmpty() ? Optional.empty()
                    : Optional.of(new StripePayments(key, webhookSecret.isEmpty() ? null : webhookSecret, null));
        }
    }

    static Backends from(Config config) {
        Repositories data = config.store().equals("memory") ? Repositories.inMemory()
                : from(MongoStore.open(config.mongoUri(), config.mongoDb()));
        return new Backends(data, Gateways.from(config));
    }

    public static Repositories from(MongoStore store) {
        return store.repositories(p -> new Repositories(p.accounts(), p.entitlements(), p.exgunAccounts(), p.animator(), p.world(),
                p.contacts(), p.raidBoss(), p.sessions(), p.wallets()));
    }
}
