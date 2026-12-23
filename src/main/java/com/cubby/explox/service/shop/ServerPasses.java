package com.cubby.explox.service.shop;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Keys;
import com.cubby.explox.gateway.GatewayException;
import com.cubby.explox.gateway.PaymentGateway;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.LoggerFactory;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Exworld passes (to host a server) and member codes, kept in step with their subscriptions. */
public final class ServerPasses {
    public static final String PASSES = "exworld_passes";
    public static final String MEMBERS = "exworld_members";

    private final WorldRepository world;
    private final Optional<PaymentGateway> payments;
    private final Clock clock;

    public ServerPasses(WorldRepository world, Optional<PaymentGateway> payments, Clock clock) {
        this.world = world;
        this.payments = payments;
        this.clock = clock;
    }

    /** Saves a new pass; an existing one with the same code is left alone. */
    public void put(String doc, String code, ObjectNode entry) {
        world.compute(doc, code, old -> old == null ? Change.put(entry, null) : Change.keep(null));
    }

    /** The entry for a typed code, with its end date brought up to date. Null if there is none. */
    public JsonNode find(String doc, String typed) {
        String code = typed.strip().toUpperCase(Locale.ROOT);
        if (code.isEmpty() || code.length() > 40 || code.contains(".") || code.startsWith("$")) return null;
        JsonNode entry = world.compute(doc, Keys.storageKey(code), Change::keep);
        if (entry == null) return null;
        long end = paidUntil(entry.path("sub").asText());
        if (end <= entry.path("expires").asLong()) return entry;
        return world.compute(doc, code, old -> {
            ObjectNode e = old.deepCopy();
            e.put("expires", Math.max(end, old.path("expires").asLong()));
            return Change.put(e, (JsonNode) e);
        });
    }

    /** A pass bought by hand starts its clock the first time it is used. */
    public long startClock(String code, long days) {
        return world.compute(PASSES, code, old -> {
            if (old.path("expires").asLong() > 0) return Change.keep(old.path("expires").asLong());
            ObjectNode e = old.deepCopy();
            long end = clock.millis() + days * 86_400_000;
            e.put("expires", end);
            return Change.put(e, end);
        });
    }

    /**
     * The end of the paid period, or 0 if unknown. An overdue subscription earns nothing: its period has moved
     * on although the month was not paid.
     */
    long paidUntil(String subscriptionId) {
        if (subscriptionId.isEmpty() || payments.isEmpty()) return 0;
        try {
            PaymentGateway.Subscription s = payments.get().subscription(subscriptionId);
            return List.of("active", "trialing").contains(s.status()) ? s.periodEndSeconds() * 1000 : 0;
        } catch (GatewayException e) {
            // Keep the dates we have while the payment service cannot be reached.
            LoggerFactory.getLogger(ServerPasses.class).warn("subscription check failed: {}", e.getMessage());
            return 0;
        }
    }

    public ObjectNode entry(long expires, String subscriptionId) {
        return Json.object().put("expires", expires).put("sub", subscriptionId).put("made", clock.millis());
    }
}
