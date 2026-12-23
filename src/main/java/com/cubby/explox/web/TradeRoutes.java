package com.cubby.explox.web;

import com.cubby.explox.service.account.SessionService;
import com.cubby.explox.service.trade.JobService;
import com.cubby.explox.service.trade.PlayerStoreService;

/** Version 2: what signed-in players sell to each other and do for each other. */
public final class TradeRoutes implements Routes {
    private final SessionService sessions;
    private final PlayerStoreService stores;
    private final JobService jobs;

    public TradeRoutes(SessionService sessions, PlayerStoreService stores, JobService jobs) {
        this.sessions = sessions;
        this.stores = stores;
        this.jobs = jobs;
    }

    @Override
    public void register(Router r) {
        r.get(PlayerRoutes.EXPLOX + "stores/goods", c -> Reply.ok(stores.goods()));
        SignedIn me = new SignedIn(r, PlayerRoutes.EXPLOX, sessions);
        me.get("stores", (c, name) -> Reply.ok(stores.list(name)));
        me.get("stores/mine", (c, name) -> Reply.ok(stores.mine(name)));
        me.get("stores/visit", (c, name) -> {
            String owner = c.query("owner");
            return Reply.ok(stores.visit(name, owner == null ? "" : owner));
        });
        me.post("stores/open", (c, name) -> Reply.ok(stores.setOpen(name, c.object())));
        me.post("stores/stock", (c, name) -> Reply.ok(stores.stock(name, c.object())));
        me.post("stores/price", (c, name) -> Reply.ok(stores.setPrice(name, c.object())));
        me.post("stores/clear", (c, name) -> Reply.ok(stores.clear(name, c.object())));
        me.post("stores/buy", (c, name) -> Reply.ok(stores.buy(name, c.object())));

        me.get("jobs", (c, name) -> Reply.ok(jobs.view(name)));
        me.post("jobs/open", (c, name) -> Reply.ok(jobs.setOpen(name, c.object())));
        me.post("jobs/offer", (c, name) -> Reply.ok(jobs.offer(name, c.object())));
        me.post("jobs/answer", (c, name) -> Reply.ok(jobs.answer(name, c.object())));
        me.post("jobs/deliver", (c, name) -> Reply.ok(jobs.deliver(name, c.object())));
        me.post("jobs/stop", (c, name) -> Reply.ok(jobs.stop(name, c.object())));
        me.post("jobs/received", (c, name) -> Reply.ok(jobs.received(name, c.object())));
    }
}
