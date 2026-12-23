package com.cubby.explox.infra.stripe;

import com.cubby.explox.domain.Catalogs;
import com.cubby.explox.domain.Json;
import com.cubby.explox.gateway.GatewayException;
import com.cubby.explox.gateway.PaymentGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.stripe.StripeClient;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.net.Webhook;
import com.stripe.param.checkout.SessionCreateParams;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

public final class StripePayments implements PaymentGateway {
    private static final long SIGNATURE_AGE_SECONDS = 300;

    private final StripeClient client;
    private final boolean testMode;
    private final String webhookSecret;

    /** @param apiBase null for the real service; tests point it at a local fake */
    public StripePayments(String key, String webhookSecret, String apiBase) {
        var builder = StripeClient.builder().setApiKey(key).setConnectTimeout(10_000).setReadTimeout(30_000);
        if (apiBase != null) builder.setApiBase(apiBase);
        this.client = builder.build();
        this.testMode = key.startsWith("sk_test_");
        this.webhookSecret = webhookSecret;
    }

    @Override
    public Session create(Checkout c) {
        try {
            return session(client.checkout().sessions().create(params(c, true)));
        } catch (StripeException e) {
            // Some accounts reject the managed_payments switch altogether.
            if (!String.valueOf(e.getMessage()).contains("managed_payments")) throw failed(e);
            try {
                return session(client.checkout().sessions().create(params(c, false)));
            } catch (StripeException again) {
                throw failed(again);
            }
        }
    }

    @Override
    public Session session(String id) {
        try {
            return session(client.checkout().sessions().retrieve(id));
        } catch (StripeException e) {
            throw failed(e);
        }
    }

    @Override
    public Subscription subscription(String id) {
        try {
            var s = client.subscriptions().retrieve(id);
            Long end = s.getCurrentPeriodEnd();
            return new Subscription(s.getStatus(), end == null ? 0 : end);
        } catch (StripeException e) {
            throw failed(e);
        }
    }

    @Override
    public Optional<JsonNode> verifiedEvent(byte[] payload, String signature) {
        if (webhookSecret == null || signature == null) return Optional.empty();
        try {
            Webhook.Signature.verifyHeader(new String(payload, StandardCharsets.UTF_8), signature, webhookSecret,
                    SIGNATURE_AGE_SECONDS);
        } catch (SignatureVerificationException e) {
            return Optional.empty();
        }
        return Json.parse(payload);
    }

    @Override
    public boolean testMode() {
        return testMode;
    }

    private static SessionCreateParams params(Checkout c, boolean optOutOfManagedPayments) {
        boolean recurring = c.interval() != null;
        var price = SessionCreateParams.LineItem.PriceData.builder().setCurrency(Catalogs.MONEY).setUnitAmount(c.cents())
                .setProductData(SessionCreateParams.LineItem.PriceData.ProductData.builder()
                        .setName(c.productName()).build());
        if (recurring) {
            price.setRecurring(SessionCreateParams.LineItem.PriceData.Recurring.builder()
                    .setInterval(c.interval().equals("week")
                            ? SessionCreateParams.LineItem.PriceData.Recurring.Interval.WEEK
                            : SessionCreateParams.LineItem.PriceData.Recurring.Interval.MONTH)
                    .build());
        }
        var p = SessionCreateParams.builder()
                .setMode(recurring ? SessionCreateParams.Mode.SUBSCRIPTION : SessionCreateParams.Mode.PAYMENT)
                .addLineItem(SessionCreateParams.LineItem.builder().setPriceData(price.build()).setQuantity(1L).build())
                .putAllMetadata(c.metadata());
        if (recurring) {
            p.setSubscriptionData(SessionCreateParams.SubscriptionData.builder().putAllMetadata(c.metadata()).build());
        }
        if (c.embeddedReturnUrl() != null) {
            p.setUiMode(SessionCreateParams.UiMode.EMBEDDED).setReturnUrl(c.embeddedReturnUrl());
        } else {
            p.setSuccessUrl(c.successUrl()).setCancelUrl(c.cancelUrl());
        }
        if (c.cardsOnly()) p.addPaymentMethodType(SessionCreateParams.PaymentMethodType.CARD);
        if (!c.shippingCountries().isEmpty()) {
            var shipping = SessionCreateParams.ShippingAddressCollection.builder();
            c.shippingCountries().forEach(country -> shipping.addAllowedCountry(
                    SessionCreateParams.ShippingAddressCollection.AllowedCountry.valueOf(country)));
            p.setShippingAddressCollection(shipping.build());
        }
        if (optOutOfManagedPayments) p.putExtraParam("managed_payments", Map.of("enabled", false));
        return p.build();
    }

    private static Session session(com.stripe.model.checkout.Session s) {
        return new Session(s.getId(), s.getUrl(), s.getClientSecret(), s.getPaymentStatus(),
                s.getMetadata() == null ? Map.of() : s.getMetadata(), s.getSubscription());
    }

    private static GatewayException failed(StripeException e) {
        return new GatewayException("Stripe: " + e.getMessage(), e);
    }
}
