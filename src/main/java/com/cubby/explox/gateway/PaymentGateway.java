package com.cubby.explox.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The card payment service. Calls throw {@link GatewayException}. */
public interface PaymentGateway {
    /**
     * @param interval      "week" or "month" for a subscription, null for a single payment
     * @param embeddedReturnUrl set for checkout inside the game page; then success and cancel are unused
     */
    record Checkout(String productName, long cents, String interval, Map<String, String> metadata,
                    String successUrl, String cancelUrl, String embeddedReturnUrl, boolean cardsOnly,
                    List<String> shippingCountries) {}

    record Session(String id, String url, String clientSecret, String paymentStatus, Map<String, String> metadata,
                   String subscriptionId) {}

    record Subscription(String status, long periodEndSeconds) {}

    Session create(Checkout checkout);

    Session session(String id);

    Subscription subscription(String id);

    /** The event, or empty if the signature does not prove it came from the payment service. */
    Optional<JsonNode> verifiedEvent(byte[] payload, String signature);

    boolean testMode();
}
