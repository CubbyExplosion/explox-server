package com.cubby.explox.service.shop;

import com.cubby.explox.domain.Catalogs;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.domain.ReturnUrl;
import com.cubby.explox.gateway.PaymentGateway;
import com.cubby.explox.service.access.SecretGate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/** Starts Explox purchases. Prices come from the catalog, never from the player. */
public final class CheckoutService {
    private static final String NOT_CONFIGURED = "payments not configured yet";
    private static final List<String> ADMINS = List.of("cubby explosion", "gurnaldst");
    private static final long MAX_CUSTOM_CENTS = 100_000;
    private static final String RENTAL_PERIOD = "week";

    private final Optional<PaymentGateway> payments;
    private final Catalogs.Explox catalog;
    private final SecretGate owner;
    private final RateLimiter starts;
    private final Optional<String> ownReturnPage;
    private final Clock clock;

    /** @param ownReturnPage where players go after paying when their game has no page of its own */
    public CheckoutService(Optional<PaymentGateway> payments, Catalogs.Explox catalog, SecretGate owner,
                           RateLimiter starts, Optional<String> ownReturnPage, Clock clock) {
        this.payments = payments;
        this.catalog = catalog;
        this.owner = owner;
        this.starts = starts;
        this.ownReturnPage = ownReturnPage;
        this.clock = clock;
    }

    /** Everything for sale, from the same list {@link #start} takes its prices from. Nothing in it is random. */
    public JsonNode products() {
        ObjectNode answer = Json.object().put("ok", true).put("enabled", payments.isPresent())
                .put("test", payments.map(PaymentGateway::testMode).orElse(false)).put("currency", Catalogs.MONEY);
        ArrayNode list = answer.putArray("products");
        catalog.oneTime().forEach((id, p) -> {
            ObjectNode gives = product(list, id, p.name(), p.cents(), "once");
            gives.put("sip", p.sip()).put("elite", p.elite()).put("discountPct", p.discountPct());
            p.items().forEach(gives.putArray("items")::add);
        });
        catalog.rentals().forEach((id, r) ->
                product(list, id, r.name(), r.cents(), RENTAL_PERIOD).put("rental", r.vehicle()));
        return answer;
    }

    private ObjectNode product(ArrayNode list, String id, String title, long cents, String paid) {
        return list.addObject().put("id", id).put("title", title).put("cents", cents)
                .put("currency", Catalogs.MONEY).put("paid", paid).put("available", inSeason(id)).putObject("gives");
    }

    private boolean inSeason(String productId) {
        return !productId.startsWith("xmas_") || Season.christmas(clock);
    }

    /** The old game's way: it says whose purchase this is. */
    public JsonNode start(Supplier<JsonNode> body, String client) {
        gateway();
        JsonNode b = body.get();
        return start(Json.text(b, "name"), b, client);
    }

    /** @param name the account that gets what is bought */
    public JsonNode start(String name, JsonNode b, String client) {
        PaymentGateway gateway = gateway();
        // Only for a game that names no page. A bad address is refused, never replaced.
        String returnUrl = b.has("returnUrl") ? b.get("returnUrl").textValue() : ownReturnPage.orElse(null);
        Rejected.unless(!name.isEmpty() && Json.truthy(b.get("productId")) && returnUrl != null,
                Reason.INVALID, "missing fields");
        String productId = Json.text(b, "productId");
        Catalogs.Product product = catalog.oneTime().get(productId);
        Catalogs.Rental rental = catalog.rentals().get(productId);
        Rejected.unless(product != null || rental != null, Reason.NOT_FOUND, "unknown product");
        Rejected.unless(inSeason(productId), Reason.GONE,
                "the Christmas packs are only sold Dec 1 - Jan 6");
        Rejected.unless(name.length() <= 100 && starts.tryAcquire(client), Reason.TOO_MANY, "slow_down");
        String base = ReturnUrl.base(returnUrl);
        boolean embedded = Json.truthy(b.get("embedded"));
        PaymentGateway.Checkout checkout = new PaymentGateway.Checkout(
                product != null ? product.name() : rental.name(),
                product != null ? product.cents() : rental.cents(),
                product != null ? null : RENTAL_PERIOD,
                Map.of("name", name, "productId", productId),
                embedded ? null : base + "?stripe=success", embedded ? null : base + "?stripe=cancel",
                embedded ? base + "?stripe=success" : null, false, List.of());
        PaymentGateway.Session session = Payments.call("stripe error", () -> gateway.create(checkout));
        ObjectNode answer = Json.object().put("ok", true);
        return embedded ? answer.put("clientSecret", session.clientSecret()) : answer.put("url", session.url());
    }

    /** A price an admin quoted for one player. The admin names are public, so the secret is what counts. */
    public JsonNode startCustom(Supplier<JsonNode> body, String client) {
        PaymentGateway gateway = gateway();
        JsonNode b = body.get();
        JsonNode amount = b.path("amountCents");
        Rejected.unless(Json.truthy(b.get("name")) && b.path("returnUrl").isTextual() && amount.isNumber()
                && amount.asDouble() > 0 && amount.asDouble() <= MAX_CUSTOM_CENTS, Reason.INVALID, "missing fields");
        Rejected.unless(starts.tryAcquire(client), Reason.TOO_MANY, "slow_down");
        owner.require(b.path("adminSecret"), client);
        Rejected.unless(ADMINS.contains(Json.text(b, "adminName").strip().toLowerCase(Locale.ROOT)), Reason.FORBIDDEN,
                "not authorized");
        String base = ReturnUrl.base(b.get("returnUrl").asText());
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("name", Json.text(b, "name"));
        metadata.put("custom", "1");
        metadata.put("sip", whole(b, "grantSip"));
        metadata.put("elite", whole(b, "grantElite"));
        metadata.put("item", Json.text(b, "grantItem"));
        String title = Json.text(b, "description");
        PaymentGateway.Checkout checkout = new PaymentGateway.Checkout(title.isEmpty() ? "Custom Bundle" : title,
                Math.round(amount.asDouble()), null, metadata, base + "?stripe=success", base + "?stripe=cancel",
                null, false, List.of());
        PaymentGateway.Session session = Payments.call("stripe error", () -> gateway.create(checkout));
        return Json.object().put("ok", true).put("url", session.url());
    }

    private PaymentGateway gateway() {
        return payments.orElseThrow(() -> new Rejected(Reason.UNAVAILABLE, NOT_CONFIGURED));
    }

    private static String whole(JsonNode body, String field) {
        return Long.toString((long) Math.max(0, Json.number(body, field, 0)));
    }
}
