package com.cubby.explox.service.shop;

import com.cubby.explox.domain.Catalogs;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.gateway.PaymentGateway;
import com.cubby.explox.repository.EntitlementRepository;
import com.cubby.explox.repository.Grant;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * The payment service's webhook: the only way Explox purchases are handed out. It may send an event twice, so
 * every grant is tied to its checkout session. A failure is reported so that it is sent again.
 */
public final class PaymentEventService {
    private static final Logger LOG = LoggerFactory.getLogger(PaymentEventService.class);

    private final Optional<PaymentGateway> payments;
    private final EntitlementRepository entitlements;
    private final Catalogs.Explox catalog;
    private final Clock clock;

    /** @param payments present only when both the key and the webhook secret are set */
    public PaymentEventService(Optional<PaymentGateway> payments, EntitlementRepository entitlements,
                               Catalogs.Explox catalog, Clock clock) {
        this.payments = payments;
        this.entitlements = entitlements;
        this.catalog = catalog;
        this.clock = clock;
    }

    /** Empty when the signature is wrong. */
    public Optional<JsonNode> verify(byte[] payload, String signature) {
        PaymentGateway gateway = payments.orElseThrow(() -> new Rejected(Reason.UNAVAILABLE));
        return gateway.verifiedEvent(payload, signature);
    }

    public void handle(JsonNode event) {
        JsonNode object = event.path("data").path("object");
        switch (event.path("type").asText()) {
            case "checkout.session.completed", "checkout.session.async_payment_succeeded" -> completed(object);
            case "customer.subscription.deleted" -> ended(object);
            default -> LOG.debug("ignored payment event {}", event.path("type").asText());
        }
    }

    private void completed(JsonNode session) {
        // Some payment methods finish the checkout before the money arrives.
        if (session.path("payment_status").asText().equals("unpaid")) return;
        JsonNode meta = session.path("metadata");
        String name = Json.text(meta, "name");
        String productId = Json.text(meta, "productId");
        String ref = session.path("id").asText();
        if (name.isEmpty() || ref.isEmpty()) return;
        if (Json.text(meta, "custom").equals("1")) {
            String item = Json.text(meta, "item");
            grant(name, new Grant((long) Json.number(meta, "sip", 0), (long) Json.number(meta, "elite", 0), 0,
                    item.isEmpty() ? List.of() : List.of(item)), ref);
        } else if (catalog.oneTime().containsKey(productId)) {
            Catalogs.Product p = catalog.oneTime().get(productId);
            grant(name, new Grant(p.sip(), p.elite(), p.discountPct(), p.items()), ref);
        } else if (catalog.rentals().containsKey(productId)) {
            entitlements.activateRental(name, catalog.rentals().get(productId).vehicle(),
                    session.path("subscription").asText());
        } else if (!meta.has("exworld") && !meta.has("merch") && !meta.has("tip")) {
            LOG.error("paid session {} has an unknown product, nothing granted", ref);
        }
    }

    private void ended(JsonNode subscription) {
        JsonNode meta = subscription.path("metadata");
        String name = Json.text(meta, "name");
        Catalogs.Rental rental = catalog.rentals().get(Json.text(meta, "productId"));
        if (!name.isEmpty() && rental != null) {
            entitlements.endRental(name, rental.vehicle(), subscription.path("id").asText());
        }
    }

    private void grant(String name, Grant grant, String ref) {
        if (!entitlements.addGrant(name, grant, ref, clock.millis())) LOG.info("session {} was already granted", ref);
    }
}
