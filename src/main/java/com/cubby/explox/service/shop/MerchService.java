package com.cubby.explox.service.shop;

import com.cubby.explox.domain.Catalogs;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.domain.ReturnUrl;
import com.cubby.explox.gateway.GatewayException;
import com.cubby.explox.gateway.PaymentGateway;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Shirts and stickers with a name printed on them, and tips. */
public final class MerchService {
    private static final String BONUSES = "exworld_merchbonus";
    private static final Pattern SESSION = Pattern.compile("cs_[A-Za-z0-9_]{1,200}");
    private static final Pattern RUDE = Pattern.compile("(?i)(fuck|shit|bitch|cunt|dick|cock|pussy|asshole|bastard"
            + "|nazi|hitler|rape|sex|porn|nigg|fag|slut|whore|kill|penis|vagina|boob|drug|weed)");

    private final Optional<PaymentGateway> payments;
    private final boolean open;
    private final Catalogs.Merch catalog;
    private final WorldRepository world;
    private final SipCodes codes;
    private final RateLimiter calls;

    public MerchService(Optional<PaymentGateway> payments, ExworldShopService.Settings settings, Catalogs.Merch catalog,
                        WorldRepository world, SipCodes codes, RateLimiter calls) {
        this.payments = payments;
        this.open = settings.open();
        this.catalog = catalog;
        this.world = world;
        this.codes = codes;
        this.calls = calls;
    }

    public JsonNode config() {
        ObjectNode out = Json.object().put("ok", true).put("enabled", open && payments.isPresent())
                .put("test", payments.map(PaymentGateway::testMode).orElse(false))
                .put("letterCents", catalog.letterCents()).put("maxLetters", catalog.maxLetters());
        out.set("sizes", Json.of(catalog.sizes()));
        ObjectNode items = out.putObject("items");
        for (String type : List.of("shirt", "sticker")) items.set(type, Json.of(catalog.items().get(type)));
        ArrayNode designs = out.putArray("designs");
        catalog.variants().values().forEach(d -> designs.addObject().put("id", d.id()).put("label", d.label())
                .put("type", d.type()));
        return out;
    }

    public JsonNode checkout(JsonNode body, String client) {
        PaymentGateway gateway = gateway("The merch shop is not open yet.");
        Catalogs.MerchDesign design = catalog.variants().get(Json.text(body, "design"));
        Rejected.unless(design != null, Reason.INVALID, "Pick a design first.");
        String name = printable(Json.text(body, "name"));
        boolean shirt = design.type().equals("shirt");
        String size = shirt ? Json.text(body, "size") : "n/a";
        Rejected.unless(!shirt || catalog.sizes().contains(size), Reason.INVALID, "Pick a size.");
        String base = ReturnUrl.base(Json.text(body, "returnUrl"));
        limit(client);
        boolean sticker = shirt && body.path("addSticker").isBoolean() && body.get("addSticker").asBoolean();
        long cents = catalog.items().get(design.type()).cents() + catalog.letterCents() * letters(name)
                + (sticker ? catalog.stickerAddonCents() : 0);
        String title = design.label() + (name.isEmpty() ? "" : " with the name " + name)
                + (sticker ? " + matching sticker" : "");
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("merch", "1");
        metadata.put("design", design.id());
        metadata.put("name", name);
        metadata.put("size", size);
        metadata.put("letters", Integer.toString(letters(name)));
        metadata.put("sticker", sticker ? "yes" : "no");
        PaymentGateway.Session session = pay(gateway, "Could not start the payment: try again soon.",
                new PaymentGateway.Checkout(title, cents, null, metadata, base + "?paid=1&ms={CHECKOUT_SESSION_ID}",
                        base + "?cancel=1", null, true, catalog.countries()));
        return Json.object().put("ok", true).put("url", session.url()).put("cents", cents);
    }

    /** A thank-you gift. The amount is checked here. */
    public JsonNode tip(JsonNode body, String client) {
        PaymentGateway gateway = gateway("Tips are not open yet.");
        long dollars = (long) Math.floor(Json.number(body, "dollars", 0));
        Rejected.unless(dollars >= catalog.tipMinDollars() && dollars <= catalog.tipMaxDollars(), Reason.INVALID,
                "A tip can be from $1 to $10.");
        String base = ReturnUrl.base(Json.text(body, "returnUrl"));
        limit(client);
        PaymentGateway.Session session = pay(gateway, "Could not start the tip: try again soon.",
                new PaymentGateway.Checkout("Tip (thank you!)", dollars * 100, null,
                        Map.of("tip", "1", "dollars", Long.toString(dollars)), base + "?tip=1", base + "?cancel=1",
                        null, true, List.of()));
        return Json.object().put("ok", true).put("url", session.url());
    }

    /** Every paid order gets one free code, always the same one for the same order. */
    public JsonNode bonus(JsonNode body, String client) {
        PaymentGateway gateway = gateway("The shop is not open yet.");
        String sid = Json.text(body, "session");
        Rejected.unless(SESSION.matcher(sid).matches(), Reason.INVALID, "bad request");
        limit(client);
        PaymentGateway.Session session;
        try {
            session = gateway.session(sid);
        } catch (GatewayException e) {
            throw new Rejected(Reason.NOT_FOUND, "Could not find that order.");
        }
        Rejected.unless("paid".equals(session.paymentStatus()) && "1".equals(session.metadata().get("merch")),
                Reason.NOT_PAID, "That order is not paid yet.");
        String fresh = codes.newCode();
        String code = world.compute(BONUSES, sid,
                old -> old == null ? Change.put(Json.of(fresh), fresh) : Change.keep(old.asText()));
        codes.ensure(code, catalog.bonusSip(), "merch");
        return Json.object().put("ok", true).put("code", code).put("sip", catalog.bonusSip())
                .put("used", codes.find(code).path("used").asBoolean());
    }

    private PaymentGateway gateway(String closed) {
        Rejected.unless(open && payments.isPresent(), Reason.UNAVAILABLE, closed);
        return payments.get();
    }

    private void limit(String client) {
        Rejected.unless(calls.tryAcquire(client), Reason.TOO_MANY, "slow down");
    }

    private static PaymentGateway.Session pay(PaymentGateway gateway, String error, PaymentGateway.Checkout checkout) {
        return Payments.call(error, () -> gateway.create(checkout));
    }

    private static int letters(String name) {
        return (int) name.chars().filter(Character::isLetter).count();
    }

    private String printable(String raw) {
        String name = raw.toUpperCase(Locale.ROOT).replaceAll("[^A-Z ]", "").replaceAll(" +", " ").strip();
        Rejected.unless(letters(name) <= catalog.maxLetters(), Reason.INVALID,
                "Names can have up to " + catalog.maxLetters() + " letters.");
        Rejected.unless(!RUDE.matcher(name.replace(" ", "")).find(), Reason.INVALID,
                "That name cannot be printed. Please pick another.");
        return name;
    }
}
