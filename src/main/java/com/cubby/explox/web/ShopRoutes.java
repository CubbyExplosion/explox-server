package com.cubby.explox.web;

import com.cubby.explox.domain.Json;
import com.cubby.explox.service.shop.CheckoutService;
import com.cubby.explox.service.shop.ExworldShopService;
import com.cubby.explox.service.shop.MerchService;
import com.cubby.explox.service.shop.PaymentEventService;
import com.cubby.explox.service.shop.SipRewardService;

/** Everything to do with buying, and the codes it hands out. */
public final class ShopRoutes implements Routes {
    private static final int WEBHOOK_BODY = 1024 * 1024;

    private final CheckoutService checkout;
    private final PaymentEventService events;
    private final ExworldShopService exworld;
    private final SipRewardService sip;
    private final MerchService merch;

    public ShopRoutes(CheckoutService checkout, PaymentEventService events, ExworldShopService exworld,
                      SipRewardService sip, MerchService merch) {
        this.checkout = checkout;
        this.events = events;
        this.exworld = exworld;
        this.sip = sip;
        this.merch = merch;
    }

    @Override
    public void register(Router r) {
        r.oldPost("/api/checkout/create-session", c -> Reply.ok(checkout.start(c::object, c.client())));
        r.get("/api/v2/products", c -> Reply.ok(checkout.products()));
        r.post("/api/checkout/create-custom-session", c -> Reply.ok(checkout.startCustom(c::object, c.client())));
        r.post("/api/checkout/webhook", this::webhook);

        r.get("/api/exworld/pay/config", c -> Reply.ok(exworld.config()));
        r.get("/api/exworld/pay/member", c -> Reply.ok(exworld.member(c.query("code"))));
        r.post("/api/exworld/pay/checkout", c -> Reply.ok(exworld.checkout(c.object(), c.client())));
        r.post("/api/exworld/pay/claim", c -> Reply.ok(exworld.claim(c.object(), c.client())));
        r.post("/api/exworld/pay/redeem", c -> Reply.ok(exworld.redeem(c.object(), c.client())));
        r.under("/api/exworld/pay/", c -> {
            if (c.method().equals("POST")) exworld.openShop();
            return Router.unknownRoute();
        });

        r.post("/api/exworld/sip/code", c -> Reply.ok(sip.noMoreCodes()));
        r.post("/api/exworld/sip/redeem", c -> Reply.ok(sip.redeem(c.object(), c.client())));
        r.unknownUnder("/api/exworld/sip/");

        r.get("/api/merch/config", c -> Reply.ok(merch.config()));
        r.post("/api/merch/bonus", c -> Reply.ok(merch.bonus(c.object(), c.client())));
        r.post("/api/merch/checkout", c -> Reply.ok(merch.checkout(c.object(), c.client())));
        r.post("/api/merch/tip", c -> Reply.ok(merch.tip(c.object(), c.client())));
        r.unknownUnder("/api/merch/");
    }

    private Reply webhook(Call c) {
        var event = events.verify(c.body(WEBHOOK_BODY), c.header("Stripe-Signature"));
        if (event.isEmpty()) return Reply.status(400, Json.object().put("error", "bad signature"));
        events.handle(event.get());
        return Reply.ok(Json.object().put("received", true));
    }
}
