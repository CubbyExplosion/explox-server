package com.cubby.explox.service.wallet;

import com.cubby.explox.domain.Currency;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Purse;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.domain.Wallet;
import com.cubby.explox.repository.Account;
import com.cubby.explox.repository.AccountRepository;
import com.cubby.explox.repository.EntitlementRepository;
import com.cubby.explox.repository.WalletRepository;
import com.cubby.explox.service.account.EntitlementService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * S.I.P. and Elite Coins, kept by the server. Money only comes from purchases, codes and a limited amount a day that
 * the game says was earned. Every change carries an id from the game, so sending it again changes nothing.
 */
public final class WalletService {
    /** @param repeated this was a repeat of an earlier request, and nothing moved now */
    public record Transfer(boolean repeated, JsonNode answer) {}

    private static final String PURCHASE = "purchase";
    private static final long KEEP_CHANGES_MS = Duration.ofDays(90).toMillis();
    private static final long DAY_MS = Duration.ofDays(1).toMillis();
    private static final String SET_ASIDE = "set_aside";

    private final WalletRepository wallets;
    private final AccountRepository accounts;
    private final EntitlementRepository entitlements;
    private final Map<Currency, Long> earnPerDay;
    /** Stops a crowd of fresh accounts from collecting a day's earnings each for one player. */
    private final long newAccountMs;
    private final Clock clock;

    public WalletService(WalletRepository wallets, AccountRepository accounts, EntitlementRepository entitlements,
                         Map<Currency, Long> earnPerDay, Duration newAccount, Clock clock) {
        this.wallets = wallets;
        this.accounts = accounts;
        this.entitlements = entitlements;
        this.earnPerDay = earnPerDay;
        this.newAccountMs = newAccount.toMillis();
        this.clock = clock;
    }

    /** Gives an account its wallet the first time, from what its old save says. */
    public void open(String name) {
        if (wallets.find(name).isPresent()) return;
        JsonNode save = accounts.find(name).map(Account::data).orElseGet(Json::object);
        wallets.open(name, OpeningBalance.of(save, entitlements.entitlementsOf(name).orElseGet(Json::object)));
    }

    public Wallet of(String name) {
        return wallets.find(name).orElseThrow(() -> new IllegalStateException("no wallet"));
    }

    public JsonNode view(String name) {
        return balances(Json.object().put("ok", true), of(name));
    }

    /** What was earned (above zero) and spent (below zero) in the game since the last time. */
    public JsonNode change(String name, JsonNode body) {
        Map<Currency, Long> asked = new EnumMap<>(Currency.class);
        ObjectNode request = Json.object();
        for (Currency c : Currency.values()) {
            asked.put(c, whole(body, c.field()));
            request.put(c.field(), asked.get(c));
        }
        long now = clock.millis();
        var entry = new WalletRepository.Entry(id("change", name, body), "change", List.of(name), request, now,
                now + KEEP_CHANGES_MS);
        JsonNode accepted = post(entry, before -> {
            Wallet w = before.getFirst();
            ObjectNode took = Json.object();
            for (Currency c : Currency.values()) {
                long amount = asked.get(c);
                if (amount < 0) {
                    w = w.pay(c, -amount).left();
                    took.put(c.field(), amount);
                } else {
                    Wallet.Earning e = w.earn(c, amount, now / DAY_MS, earnPerDay.get(c));
                    w = e.wallet();
                    took.put(c.field(), e.accepted());
                }
            }
            return new WalletRepository.Outcome(List.of(w), took);
        }).answer();
        ObjectNode answer = Json.object().put("ok", true);
        answer.set("accepted", accepted);
        return balances(answer, of(name));
    }

    /** Moves money from one player to another in one step: it leaves the first exactly when it reaches the second. */
    public Transfer transfer(String from, String to, String kind, JsonNode body) {
        Currency currency = body.has("currency") ? Currency.of(Json.text(body, "currency")) : Currency.SIP;
        long amount = whole(body, "amount");
        Rejected.unless(amount > 0, Reason.INVALID, "bad amount");
        Rejected.unless(!from.equals(to), Reason.INVALID, "that is you");
        requireMaySend(from, to);
        ObjectNode request = Json.object().put("to", to).put("kind", kind).put("currency", currency.field())
                .put("amount", amount);
        var entry = new WalletRepository.Entry(id("transfer", from, body), kind, List.of(from, to), request,
                clock.millis(), null);
        WalletRepository.Posted posted = post(entry, before -> handOver(before, currency, amount));
        return new Transfer(posted.repeated(), balances(Json.object().put("ok", true), of(from)));
    }

    private void requireMaySend(String from, String to) {
        Long since = accounts.findWithoutSave(from).map(Account::signupAt).orElse(null);
        Rejected.unless(since == null || clock.millis() - since >= newAccountMs, Reason.FORBIDDEN,
                "new accounts can send S.I.P. after one day");
        Rejected.unless(wallets.find(to).isPresent(), Reason.NOT_FOUND, "that player cannot get S.I.P. yet");
    }

    /** From the first wallet to the last. Bought money stays bought money. */
    private static WalletRepository.Outcome handOver(List<Wallet> before, Currency currency, long amount) {
        Wallet.Payment payment = before.getFirst().pay(currency, amount);
        Wallet receiver = before.getLast().plus(currency, payment.paid());
        return new WalletRepository.Outcome(List.of(payment.left(), receiver), Json.object());
    }

    /**
     * Pays S.I.P. for something in the shared world, which changes hands in the same step or not at all.
     *
     * @param seller  who gets the money, or null when it goes to nobody
     * @param request what is bought at what price; the same id for anything else is refused
     */
    public Transfer purchase(String buyer, String seller, long price, JsonNode request, JsonNode body,
                             List<WalletRepository.Swap> swaps) {
        if (seller != null) requireMaySend(buyer, seller);
        List<String> both = seller == null ? List.of(buyer) : List.of(buyer, seller);
        var entry = new WalletRepository.Entry(id(PURCHASE, buyer, body), PURCHASE, both, request, clock.millis(), null);
        WalletRepository.Posted posted = checked(entry.request(), wallets.post(entry, swaps, before -> seller == null
                ? new WalletRepository.Outcome(List.of(before.getFirst().pay(Currency.SIP, price).left()), Json.object())
                : handOver(before, Currency.SIP, price)));
        return new Transfer(posted.repeated(), view(buyer));
    }

    /** The answer to a purchase that was already made with this id. */
    public Optional<JsonNode> repeatedPurchase(String buyer, JsonNode request, JsonNode body) {
        return repeated(PURCHASE, buyer, request, body);
    }

    private Optional<JsonNode> repeated(String kind, String name, JsonNode request, JsonNode body) {
        return wallets.posted(id(kind, name, body)).map(p -> {
            checked(request, p);
            return view(name);
        });
    }

    /**
     * Takes S.I.P. out of a wallet for somebody who has to earn it first. The ledger remembers for good which part of
     * it was bought, so whoever gets it later gets it as what it was.
     *
     * @param swaps where the shared world remembers what the money is for
     */
    public Transfer setAside(String from, String to, long amount, JsonNode request, JsonNode body,
                             List<WalletRepository.Swap> swaps) {
        requireMaySend(from, to);
        var entry = new WalletRepository.Entry(id(SET_ASIDE, from, body), SET_ASIDE, List.of(from), request,
                clock.millis(), null);
        WalletRepository.Posted posted = checked(request, wallets.post(entry, swaps, before -> {
            Wallet.Payment payment = before.getFirst().pay(Currency.SIP, amount);
            return new WalletRepository.Outcome(List.of(payment.left()), Json.object()
                    .put("earned", payment.paid().earned()).put("bought", payment.paid().bought()));
        }));
        return new Transfer(posted.repeated(), view(from));
    }

    public Optional<JsonNode> repeatedSetAside(String from, JsonNode request, JsonNode body) {
        return repeated(SET_ASIDE, from, request, body);
    }

    /** What {@link #setAside} took with this request id, as it left the wallet. */
    public Purse wasSetAside(String from, String requestId) {
        JsonNode taken = wallets.posted(id(SET_ASIDE, from, Json.object().put("id", requestId)))
                .orElseThrow(() -> new IllegalStateException("no money was set aside")).answer();
        return new Purse(taken.get("earned").asLong(), taken.get("bought").asLong());
    }

    /** Pays out a part of what was set aside, for what the swaps say. Once per id, like every change. */
    public Transfer payFromAside(String to, String kind, Purse part, JsonNode request, JsonNode body,
                                 List<WalletRepository.Swap> swaps) {
        var entry = new WalletRepository.Entry(id(kind, to, body), kind, List.of(to), request, clock.millis(), null);
        WalletRepository.Posted posted = checked(request, wallets.post(entry, swaps, before ->
                new WalletRepository.Outcome(List.of(before.getFirst().plus(Currency.SIP, part)), Json.object())));
        return new Transfer(posted.repeated(), view(to));
    }

    public Optional<JsonNode> repeatedPayment(String to, String kind, JsonNode request, JsonNode body) {
        return repeated(kind, to, request, body);
    }

    /** Puts everything bought and not yet handed out into the wallet, as bought money. */
    public JsonNode claimPurchases(String name) {
        List<JsonNode> claimed = wallets.claimGrants(name, (wallet, grant) -> {
            Wallet w = wallet;
            for (Currency c : Currency.values()) w = w.plus(c, new Purse(0, grant.path(c.field()).asLong()));
            return w;
        });
        ObjectNode answer = Json.object().put("ok", true);
        ArrayNode list = answer.putArray("claimed");
        claimed.forEach(g -> list.add(EntitlementService.withoutReference(g)));
        return balances(answer, of(name));
    }

    private WalletRepository.Posted post(WalletRepository.Entry entry,
                                         Function<List<Wallet>, WalletRepository.Outcome> rule) {
        return checked(entry.request(), wallets.post(entry, rule));
    }

    private static WalletRepository.Posted checked(JsonNode request, WalletRepository.Posted posted) {
        Rejected.unless(posted.request().toString().equals(request.toString()), Reason.CONFLICT,
                "that id was already used");
        return posted;
    }

    private static String id(String kind, String name, JsonNode body) {
        String id = Json.text(body, "id");
        Rejected.unless(id.matches("[A-Za-z0-9_-]{8,64}"), Reason.INVALID, "bad id");
        return kind + ":" + id + ":" + name;
    }

    /** A whole number of a size that money can have. */
    public static long whole(JsonNode body, String field) {
        double v = Json.number(body, field, 0);
        Rejected.unless(v == Math.rint(v) && Math.abs(v) <= Wallet.MAX, Reason.INVALID, "bad amount");
        return (long) v;
    }

    private static ObjectNode balances(ObjectNode answer, Wallet w) {
        ObjectNode bought = Json.object();
        for (Currency c : Currency.values()) {
            answer.put(c.field(), w.purse(c).total());
            bought.put(c.field(), w.purse(c).bought());
        }
        answer.set("bought", bought);
        return answer;
    }
}
