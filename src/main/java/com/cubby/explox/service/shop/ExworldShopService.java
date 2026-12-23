package com.cubby.explox.service.shop;

import com.cubby.explox.domain.Catalogs;
import com.cubby.explox.domain.Codes;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.domain.ReturnUrl;
import com.cubby.explox.gateway.PaymentGateway;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** The Exworld shop: fixed packs and passes, paid on the payment service's own page. */
public final class ExworldShopService {
    private static final String CODES = "exworld_codes";
    private static final String CLAIMS = "exworld_claims";
    private static final Pattern SESSION = Pattern.compile("cs_[A-Za-z0-9_]{10,200}");
    private static final long FIRST_PERIOD_MS = 31L * 86_400_000;

    private final Optional<PaymentGateway> payments;
    private final Settings settings;
    private final WorldRepository world;
    private final ServerPasses passes;
    private final Catalogs catalogs;
    private final Codes codes;
    private final RateLimiter calls;
    private final Clock clock;

    /** @param open a parent has set EXWORLD_SHOP=on */
    public record Settings(boolean open) {}

    public ExworldShopService(Optional<PaymentGateway> payments, Settings settings, WorldRepository world,
                              ServerPasses passes, Catalogs catalogs, Codes codes, RateLimiter calls, Clock clock) {
        this.payments = payments;
        this.settings = settings;
        this.world = world;
        this.passes = passes;
        this.catalogs = catalogs;
        this.codes = codes;
        this.calls = calls;
        this.clock = clock;
    }

    public JsonNode config() {
        ObjectNode out = Json.object().put("ok", true).put("enabled", settings.open() && payments.isPresent())
                .put("test", payments.map(PaymentGateway::testMode).orElse(false));
        ArrayNode list = out.putArray("products");
        for (String id : List.of("exip100", "exip1000", "exip100000", "mp_pass", "member")) {
            Catalogs.ExworldProduct p = catalogs.exworld().get(id);
            list.addObject().put("id", id).put("name", p.name()).put("cents", p.cents()).put("kind", p.kind())
                    .put("amount", p.amount());
        }
        return out;
    }

    public JsonNode member(String code) {
        JsonNode entry = passes.find(ServerPasses.MEMBERS, code == null ? "" : code);
        boolean active = entry != null && entry.path("expires").asLong() > clock.millis();
        return Json.object().put("ok", true).put("active", active)
                .put("expires", active ? entry.path("expires").asLong() : 0);
    }

    /** The gateway, only while the shop is open. */
    public PaymentGateway openShop() {
        Rejected.unless(settings.open() && payments.isPresent(), Reason.UNAVAILABLE, "The shop is not open yet.");
        return payments.get();
    }

    public JsonNode checkout(JsonNode body, String client) {
        PaymentGateway gateway = openShop();
        String id = Json.text(body, "product");
        Catalogs.ExworldProduct product = catalogs.exworld().get(id);
        Rejected.unless(product != null, Reason.NOT_FOUND, "unknown product");
        String base = ReturnUrl.base(Json.text(body, "returnUrl"));
        Rejected.unless(calls.tryAcquire(client), Reason.TOO_MANY, "slow down");
        // Members pay half for everything except the membership itself.
        boolean member = !product.kind().equals("member")
                && member(Json.text(body, "member")).path("active").asBoolean();
        PaymentGateway.Checkout checkout = new PaymentGateway.Checkout(
                product.name() + (member ? " (member price)" : ""),
                member ? Math.round(product.cents() / 2.0) : product.cents(),
                product.subscription() ? "month" : null, Map.of("exworld", "1", "product", id),
                base + "?exs={CHECKOUT_SESSION_ID}", base + "?exs=cancel", null, true, List.of());
        PaymentGateway.Session session = Payments.call("Could not start the payment: try again soon.",
                () -> gateway.create(checkout));
        return Json.object().put("ok", true).put("url", session.url());
    }

    /**
     * Back from paying: confirms with the payment service and hands over the code. One session gives one code
     * however often, or however many at once, it is claimed.
     */
    public JsonNode claim(JsonNode body, String client) {
        PaymentGateway gateway = openShop();
        String sid = Json.text(body, "session").strip();
        Rejected.unless(SESSION.matcher(sid).matches(), Reason.INVALID, "bad session");
        Rejected.unless(calls.tryAcquire(client), Reason.TOO_MANY, "slow down");
        JsonNode done = world.compute(CLAIMS, sid, Change::keep);
        if (done != null) return handOver(done, true);
        PaymentGateway.Session session = Payments.call("Could not check that payment.", () -> gateway.session(sid));
        Rejected.unless("1".equals(session.metadata().get("exworld")), Reason.NOT_PAID, "That is not an Exworld payment.");
        Rejected.unless("paid".equals(session.paymentStatus()), Reason.NOT_PAID, "That payment is not finished yet.");
        Catalogs.ExworldProduct product = catalogs.exworld().get(session.metadata().get("product"));
        Rejected.unless(product != null, Reason.NOT_PAID, "unknown product");
        ObjectNode result = result(product, session.subscriptionId());
        JsonNode winner = world.compute(CLAIMS, sid,
                old -> old == null ? Change.put(result, (JsonNode) result) : Change.keep(old));
        return handOver(winner, winner != result);
    }

    public JsonNode redeem(JsonNode body, String client) {
        openShop();
        String code = Json.text(body, "code").strip().toUpperCase(Locale.ROOT);
        Rejected.unless(calls.tryAcquire(client), Reason.TOO_MANY, "slow down");
        Rejected.unless(code.matches("[A-Z0-9-]{1,40}"), Reason.INVALID, "That code is not valid.");
        String outcome = world.compute(CODES, code, old -> {
            if (old == null) return Change.keep("That code is not valid.");
            if (old.path("used").asBoolean()) return Change.keep("That code was already used.");
            ObjectNode e = old.deepCopy();
            e.put("used", true).put("usedAt", clock.millis());
            return Change.put(e, "");
        });
        Rejected.unless(outcome.isEmpty(), Reason.INVALID, outcome);
        long amount = world.compute(CODES, code, Change::keep).path("amount").asLong();
        return Json.object().put("ok", true).put("amount", amount);
    }

    private ObjectNode result(Catalogs.ExworldProduct product, String subscriptionId) {
        ObjectNode r = Json.object().put("kind", product.kind());
        if (product.kind().equals("exip")) {
            return r.put("code", codes.prefixed("EXIP")).put("amount", product.amount());
        }
        String sub = subscriptionId == null ? "" : subscriptionId;
        long end = Math.max(clock.millis() + FIRST_PERIOD_MS, passes.paidUntil(sub));
        r.put("code", codes.prefixed(product.kind().equals("member") ? "MEM" : "EXP")).put("expires", end);
        return r.put("sub", sub);
    }

    // Creating the code here, every time, repairs a claim that was interrupted half way.
    private JsonNode handOver(JsonNode claim, boolean again) {
        String kind = claim.path("kind").asText();
        String code = claim.path("code").asText();
        if (kind.equals("exip")) {
            ObjectNode entry = Json.object().put("amount", claim.path("amount").asLong()).put("used", false)
                    .put("made", clock.millis());
            world.compute(CODES, code, old -> old == null ? Change.put(entry, null) : Change.keep(null));
        } else {
            ObjectNode entry = passes.entry(claim.path("expires").asLong(), claim.path("sub").asText());
            if (kind.equals("pass")) entry.put("days", 31).put("note", "stripe");
            passes.put(kind.equals("member") ? ServerPasses.MEMBERS : ServerPasses.PASSES, code, entry);
        }
        ObjectNode out = Json.object().put("ok", true);
        out.setAll((ObjectNode) claim.deepCopy());
        out.remove("sub");
        return again ? out.put("again", true) : out;
    }
}
