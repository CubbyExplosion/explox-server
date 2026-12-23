package com.cubby.explox.app;

import com.cubby.explox.domain.Allowance;
import com.cubby.explox.domain.Catalogs;
import com.cubby.explox.domain.ChatFilter;
import com.cubby.explox.domain.Codes;
import com.cubby.explox.domain.Currency;
import com.cubby.explox.domain.Passwords;
import com.cubby.explox.domain.PublicText;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.gateway.PaymentGateway;
import com.cubby.explox.infra.crypto.Argon2Hasher;
import com.cubby.explox.repository.AccountRepository;
import com.cubby.explox.service.access.SecretGate;
import com.cubby.explox.service.account.AccountService;
import com.cubby.explox.service.account.AnimatorService;
import com.cubby.explox.service.account.EntitlementService;
import com.cubby.explox.service.account.LeaderboardService;
import com.cubby.explox.service.account.LegacyAccounts;
import com.cubby.explox.service.account.PasswordSweep;
import com.cubby.explox.service.account.SessionService;
import com.cubby.explox.service.account.SignInService;
import com.cubby.explox.service.account.VisitService;
import com.cubby.explox.service.ai.AiGuard;
import com.cubby.explox.service.ai.DailyQuota;
import com.cubby.explox.service.ai.SuinService;
import com.cubby.explox.service.ai.TutorService;
import com.cubby.explox.service.contact.ContactService;
import com.cubby.explox.service.duel.DuelService;
import com.cubby.explox.service.friends.Bell;
import com.cubby.explox.service.friends.FriendService;
import com.cubby.explox.service.friends.MessageService;
import com.cubby.explox.service.live.EventService;
import com.cubby.explox.service.live.MailboxService;
import com.cubby.explox.service.live.PostOffice;
import com.cubby.explox.service.live.PresenceService;
import com.cubby.explox.service.multiplayer.MultiplayerService;
import com.cubby.explox.service.shop.CheckoutService;
import com.cubby.explox.service.shop.ExworldShopService;
import com.cubby.explox.service.shop.MerchService;
import com.cubby.explox.service.shop.PaymentEventService;
import com.cubby.explox.service.shop.ServerPasses;
import com.cubby.explox.service.shop.SipCodes;
import com.cubby.explox.service.shop.SipRewardService;
import com.cubby.explox.service.social.ChatService;
import com.cubby.explox.service.social.ModerationService;
import com.cubby.explox.service.social.OsRoomService;
import com.cubby.explox.service.social.SocialService;
import com.cubby.explox.service.social.SocialStore;
import com.cubby.explox.service.social.TalkRules;
import com.cubby.explox.service.trade.JobService;
import com.cubby.explox.service.trade.PlayerStoreService;
import com.cubby.explox.service.wallet.WalletService;
import com.cubby.explox.service.world.BossService;
import com.cubby.explox.service.world.DeathDropService;
import com.cubby.explox.service.world.FortService;
import com.cubby.explox.service.world.LandMarketService;
import com.cubby.explox.service.world.PropertyService;
import com.cubby.explox.service.world.RaidBossService;
import com.cubby.explox.service.world.TerritoryService;
import com.cubby.explox.service.world.WorldRules;
import com.cubby.explox.web.AccountRoutes;
import com.cubby.explox.web.AiRoutes;
import com.cubby.explox.web.ClientAddress;
import com.cubby.explox.web.ContactRoutes;
import com.cubby.explox.web.FriendRoutes;
import com.cubby.explox.web.HttpApp;
import com.cubby.explox.web.LiveRoutes;
import com.cubby.explox.web.MultiplayerRoutes;
import com.cubby.explox.web.OwnerRoutes;
import com.cubby.explox.web.PaymentPages;
import com.cubby.explox.web.PlayerRoutes;
import com.cubby.explox.web.Routes;
import com.cubby.explox.web.ShopRoutes;
import com.cubby.explox.web.TogetherRoutes;
import com.cubby.explox.web.TradeRoutes;
import com.cubby.explox.web.WorldRoutes;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Builds the whole server: the one place that knows how the parts fit together. */
public final class Application implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(Application.class);
    private static final Duration DAY = Duration.ofDays(1);
    private static final Duration HOUR = Duration.ofHours(1);
    private static final Duration TEN_MINUTES = Duration.ofMinutes(10);
    private static final Duration MINUTE = Duration.ofMinutes(1);

    private final Config config;
    private final Backends.Repositories data;
    private final Backends.Gateways outside;
    private final Clock clock;
    private final ChatFilter filter = new ChatFilter();
    private final PublicText publicText = new PublicText(filter);
    private final Codes codes = new Codes();
    private final Catalogs catalogs = Catalogs.load();
    private final Passwords passwords = new Passwords(new Argon2Hasher());
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("timer").daemon().factory());
    private final HttpApp http;
    private MultiplayerService multiplayer;
    private MessageService messages;
    private JobService jobs;

    public Application(Config config, Backends backends, Clock clock) {
        this.config = config;
        this.data = backends.data();
        this.outside = backends.outside();
        this.clock = clock;
        this.http = new HttpApp(config.port(), new ClientAddress(config.clientIpHeader(), config.proxyHops()),
                limit(config.requestsPerMinute(), MINUTE), config.accounts().oldRoutes(), routes());
    }

    public void start() throws Exception {
        if (config.accounts().oldRoutes()) {
            LOG.warn("LEGACY_INSECURE_ROUTES is on: anybody can read and change accounts that have not moved yet");
        }
        http.start();
        every(100, multiplayer::broadcastPositions);
        every(20_000, multiplayer::sweep);
        // Soon after the start as well: a free host sleeps before an hour is over.
        timer.schedule(safely(messages::sweep), 1, TimeUnit.MINUTES);
        every(HOUR.toMillis(), messages::sweep);
        every(MINUTE.toMillis(), jobs::sweep);
        if (config.accounts().protectOldPasswords()) {
            for (AccountRepository accounts : List.of(data.accounts(), data.exgunAccounts())) {
                timer.execute(safely(new PasswordSweep(accounts, passwords)));
            }
        }
    }

    public int port() {
        return http.port();
    }

    @Override
    public void close() throws Exception {
        timer.shutdownNow();
        http.close();
    }

    private void every(long millis, Runnable task) {
        timer.scheduleAtFixedRate(safely(task), millis, millis, TimeUnit.MILLISECONDS);
    }

    /** A scheduled task that throws is never run again, so failures are logged instead. */
    private static Runnable safely(Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                LOG.error("timer task failed", e);
            }
        };
    }

    private RateLimiter limit(int max, Duration window) {
        return new RateLimiter(clock, max, window);
    }

    private SecretGate secret(String secret, String wrong, String tooMany) {
        return new SecretGate(secret, limit(10, TEN_MINUTES), new SecretGate.Messages(wrong, tooMany));
    }

    private List<Routes> routes() {
        SecretGate owner = secret(config.contactOwnerKey(), "Wrong key.", "Too many wrong keys \u2014 try again later.");
        WalletService wallet = new WalletService(data.wallets(), data.accounts(), data.entitlements(),
                Map.of(Currency.SIP, (long) config.accounts().sipPerDay(),
                        Currency.ELITE, (long) config.accounts().elitePerDay()),
                Duration.ofHours(config.accounts().giftsAfterHours()), clock);
        SocialStore choices = new SocialStore(data.world(), clock);
        SocialService social = new SocialService(choices, data.accounts());
        ModerationService moderation = new ModerationService(data.world(), clock);
        TalkRules talk = new TalkRules(filter, new TalkRules.Limits(config.chatOpen(),
                new RateLimiter(clock, 8, Duration.ofSeconds(15), Duration.ofSeconds(1)),
                limit(40, Duration.ofSeconds(15))), social, moderation, codes, clock);
        ChatService chat = new ChatService(data.world(), talk, social, moderation);
        CheckoutService checkout = new CheckoutService(outside.exploxPayments(), catalogs.explox(),
                secret(config.adminCheckoutSecret(), "not authorized", "slow_down"), limit(20, MINUTE),
                ownReturnPage(), clock);
        LegacyAccounts oldExplox = legacy(data.accounts());
        LegacyAccounts oldExgun = legacy(data.exgunAccounts());
        PlayerRoutes.Realm explox = realm("explox", data.accounts(), wallet::open);
        PlayerRoutes.Realm exgun = realm("exgun", data.exgunAccounts(), name -> { });
        AnimatorService animator = new AnimatorService(data.animator(), clock);
        EntitlementService entitlements = new EntitlementService(data.entitlements());
        PropertyService property = new PropertyService(data.world(), filter);
        TerritoryService territories = new TerritoryService(data.world());
        BossService bosses = new BossService(data.world(), clock);
        PresenceService presence = new PresenceService(publicText, social, clock);
        MailboxService mail = new MailboxService(filter, clock);
        Bell bell = new Bell(mail, talk);
        FriendService friends = new FriendService(choices, social, data.accounts(), talk, bell, limit(10, HOUR), clock);
        messages = new MessageService(data.world(), friends, choices, talk, moderation, bell, clock);
        EventService events = new EventService(limit(1, TEN_MINUTES), clock);

        DuelService duels = new DuelService(social, mail, new DuelService.Limits(limit(6, MINUTE),
                new RateLimiter(clock, 2, Duration.ofSeconds(1), Duration.ofMillis(500)),
                new Allowance(clock, 30, Duration.ofSeconds(3))), clock);
        PostOffice post = new PostOffice(mail, social, duels, wallet, publicText, new PostOffice.Rules(
                config.accounts().owners(), config.chatOpen(), limit(240, MINUTE)));
        WorldRules rules = new WorldRules(bosses, territories, catalogs.world(),
                new WorldRules.Limits(limit(6, Duration.ofSeconds(1)), limit(2, Duration.ofSeconds(1))));
        LandMarketService market = new LandMarketService(data.world(), catalogs.world().lots(), wallet, social, post,
                limit(30, MINUTE));
        FortService forts = new FortService(data.world(), catalogs.world().forts(), new FortService.Limits(
                limit(4, Duration.ofSeconds(1)), new Allowance(clock, 400, MINUTE), new Allowance(clock, 12, MINUTE)), clock);
        jobs = new JobService(data.world(), catalogs.trade().jobs(), wallet, social, post,
                new JobService.Limits(limit(60, MINUTE), limit(6, MINUTE), limit(3, TEN_MINUTES)), clock);
        PlayerStoreService stores = new PlayerStoreService(data.world(), catalogs.trade().store(), wallet, social, post,
                limit(60, MINUTE));
        return List.of(
                new PlayerRoutes(explox, exgun, new PlayerRoutes.Belongings(wallet, entitlements, animator,
                        new VisitService(explox.saves(), social, publicText), checkout), limit(60, MINUTE)),
                new TogetherRoutes(explox.sessions(), exgun.sessions(),
                        new TogetherRoutes.Live(presence, post, events, duels), new TogetherRoutes.Social(chat, social),
                        new TogetherRoutes.World(property, rules, forts, market)),
                new FriendRoutes(explox.sessions(), friends, messages),
                new TradeRoutes(explox.sessions(), stores, jobs),
                new OwnerRoutes(owner, moderation, chat, messages, explox.signIn(), exgun.signIn()),
                new AccountRoutes(new AccountRoutes.OldRealm(oldExplox, explox.saves()),
                        new AccountRoutes.OldRealm(oldExgun, exgun.saves()),
                        new LeaderboardService(data.accounts(), clock), animator, entitlements),
                new WorldRoutes(property, territories, bosses, new DeathDropService(data.world(), clock),
                        new RaidBossService(data.raidBoss(), filter, limit(1, Duration.ofMillis(900)), clock), oldExplox),
                new LiveRoutes(presence, mail, events, chat, friendRooms(), oldExplox, oldExgun),
                new ContactRoutes(new ContactService(data.contacts(), filter, codes,
                        new ContactService.Limits(limit(6, HOUR), limit(200, DAY), limit(20, DAY)), owner, clock)),
                ai(), shop(checkout), new PaymentPages(), multiplayer());
    }

    private Optional<String> ownReturnPage() {
        return config.publicUrl().isEmpty() ? Optional.empty() : Optional.of(config.publicUrl() + PaymentPages.PATH);
    }

    private PlayerRoutes.Realm realm(String name, AccountRepository accounts, Consumer<String> onSignIn) {
        SessionService sessions = new SessionService(data.sessions(), name, codes, clock);
        SignInService signIn = new SignInService(accounts, passwords, sessions, filter, new SignInService.Limits(
                limit(10, HOUR), limit(30, TEN_MINUTES), limit(10, TEN_MINUTES), limit(100, HOUR)), onSignIn, clock);
        return new PlayerRoutes.Realm(signIn, sessions, new AccountService(accounts, clock));
    }

    private LegacyAccounts legacy(AccountRepository accounts) {
        return new LegacyAccounts(accounts, passwords, filter, limit(30, TEN_MINUTES), clock);
    }

    private OsRoomService friendRooms() {
        RateLimiter talk = new RateLimiter(clock, 8, Duration.ofSeconds(15), Duration.ofSeconds(1));
        return new OsRoomService(filter, talk, limit(60, TEN_MINUTES), config.chatOpen(), clock);
    }

    private Routes ai() {
        Config.Ai ai = config.ai();
        var moderation = outside.moderation();
        Optional<SuinService.Chat> chat = moderation.flatMap(m -> outside.suinChat().map(model ->
                new SuinService.Chat(model, new AiGuard(m, limit(ai.chatsPerHour(), HOUR),
                        quota("suin_chat", ai.chatsPerDay())))));
        String failure = ai.imageSource().equals("free") ? "busy" : "image_failed";
        Optional<SuinService.Pictures> pictures = moderation.flatMap(m -> outside.suinImages().map(images ->
                new SuinService.Pictures(images, new AiGuard(m, limit(ai.imagesPerHour(), HOUR),
                        quota("suin_image", ai.imagesPerDay())), failure)));
        Optional<TutorService.Helper> tutor = moderation.flatMap(m -> outside.tutor().map(model ->
                new TutorService.Helper(model, new AiGuard(m, limit(ai.tutorPerHour(), HOUR),
                        quota("printlab", ai.tutorPerDay())))));
        return new AiRoutes(new SuinService(chat, pictures), new TutorService(tutor, filter));
    }

    private DailyQuota quota(String feature, int perDay) {
        return new DailyQuota(data.world(), clock, feature, perDay);
    }

    private Routes shop(CheckoutService checkout) {
        ExworldShopService.Settings settings = new ExworldShopService.Settings(config.shopOpen());
        SipCodes sipCodes = new SipCodes(data.world(), codes, clock);
        Optional<PaymentGateway> webhook = config.stripeWebhookSecret().isEmpty() ? Optional.empty()
                : outside.exploxPayments();
        return new ShopRoutes(
                checkout,
                new PaymentEventService(webhook, data.entitlements(), catalogs.explox(), clock),
                new ExworldShopService(outside.exworldPayments(), settings, data.world(), passes(), catalogs, codes,
                        limit(30, MINUTE), clock),
                new SipRewardService(sipCodes, data.accounts(), data.entitlements(), limit(20, MINUTE), clock),
                new MerchService(outside.exworldPayments(), settings, catalogs.merch(), data.world(), sipCodes,
                        limit(20, MINUTE)));
    }

    private ServerPasses passes() {
        return new ServerPasses(data.world(), outside.exworldPayments(), clock);
    }

    private Routes multiplayer() {
        multiplayer = new MultiplayerService(passes(), filter, codes,
                secret(config.exworldAdminSecret(), "not allowed", "slow down"), config.chatOpen(), clock);
        return new MultiplayerRoutes(multiplayer);
    }
}
