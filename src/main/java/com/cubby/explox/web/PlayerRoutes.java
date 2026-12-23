package com.cubby.explox.web;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.service.account.AccountService;
import com.cubby.explox.service.account.AnimatorService;
import com.cubby.explox.service.account.EntitlementService;
import com.cubby.explox.service.account.SessionService;
import com.cubby.explox.service.account.SignInService;
import com.cubby.explox.service.account.VisitService;
import com.cubby.explox.service.shop.CheckoutService;
import com.cubby.explox.service.wallet.WalletService;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Supplier;

/** Version 2: signing in, and everything that belongs to the account that is signed in. */
public final class PlayerRoutes implements Routes {
    static final String EXPLOX = "/api/v2/";
    static final String EXGUN = "/api/v2/exgun/";
    private static final int SAVE_BODY = 8 * 1024 * 1024;
    private static final int PROJECT_BODY = 15 * 1024 * 1024;

    /** One game's accounts. */
    public record Realm(SignInService signIn, SessionService sessions, AccountService saves) {}

    /** What only Explox accounts have. */
    public record Belongings(WalletService wallet, EntitlementService entitlements, AnimatorService animator,
                             VisitService visits, CheckoutService checkout) {}

    private final Realm explox;
    private final Realm exgun;
    private final Belongings own;
    private final RateLimiter heavy;

    /** @param heavy how often one account may do each thing that costs a lot of memory or storage */
    public PlayerRoutes(Realm explox, Realm exgun, Belongings own, RateLimiter heavy) {
        this.explox = explox;
        this.exgun = exgun;
        this.own = own;
        this.heavy = heavy;
    }

    @Override
    public void register(Router r) {
        SignedIn me = signingIn(r, EXPLOX, explox);
        me.get("save", (c, name) -> saved(explox.saves().loadWith(name, own.wallet().of(name))));
        me.post("save", (c, name) -> {
            var save = explox.saves().toStore(c.json(limited(name, SAVE_BODY)), own.wallet().of(name));
            return store(explox.saves(), c, name, save, () -> Reply.ok(own.wallet().view(name)));
        });
        me.get("animator", (c, name) -> Reply.ok(own.animator().load(name)));
        me.post("animator", (c, name) -> {
            own.animator().save(name, c.json(limited("animator:" + name, PROJECT_BODY)));
            return Reply.done();
        });
        me.get("wallet", (c, name) -> Reply.ok(own.wallet().view(name)));
        me.post("wallet/change", (c, name) -> Reply.ok(own.wallet().change(name, c.object(limited("wallet:" + name, Call.SMALL_BODY)))));
        me.get("entitlements", (c, name) -> Reply.ok(own.entitlements().of(name)));
        me.post("entitlements/claim", (c, name) -> Reply.ok(own.wallet().claimPurchases(name)));
        me.post("checkout", (c, name) -> Reply.ok(own.checkout().start(name, c.object(), c.client())));
        me.under("visit/", (c, name) -> {
            if (!c.method().equals("GET")) return Router.notFound();
            limited("visit:" + name, 0);
            return Reply.ok(own.visits().visit(name, Call.decodeSegment(c.rest())));
        });

        SignedIn exgunMe = signingIn(r, EXGUN, exgun);
        exgunMe.get("save", (c, name) -> saved(exgun.saves().loadVersion(name)));
        exgunMe.post("save", (c, name) -> store(exgun.saves(), c, name,
                c.json(limited("exgun:" + name, SAVE_BODY)), Reply::done));
    }

    private static Reply saved(AccountService.Saved save) {
        return Reply.ok(save.data()).withVersion(save.version());
    }

    /** With a version, nothing newer is overwritten. Without one the last save wins, as it always did. */
    private static Reply store(AccountService saves, Call c, String name, Optional<JsonNode> save,
                               Supplier<Reply.Value> answer) {
        OptionalLong known = c.replaces();
        if (known.isPresent()) {
            long version = saves.saveOver(name, save, known.getAsLong());
            return answer.get().withVersion(version);
        }
        saves.save(name, save);
        return answer.get();
    }

    private static SignedIn signingIn(Router r, String base, Realm realm) {
        r.post(base + "signup", c -> Reply.ok(realm.signIn().signUp(c.object(), c.client())));
        r.post(base + "signin", c -> Reply.ok(realm.signIn().signIn(c.object(), c.client())));
        SignedIn me = new SignedIn(r, base, realm.sessions());
        me.get("me", (c, name) -> Reply.ok(Json.object().put("ok", true).put("name", name)));
        me.post("signout", (c, name) -> {
            realm.sessions().end(c.token());
            return Reply.done();
        });
        me.post("signout-everywhere", (c, name) -> {
            realm.sessions().endAll(name);
            return Reply.done();
        });
        me.post("password", (c, name) -> Reply.ok(realm.signIn().changePassword(name, c.object(), c.client())));
        return me;
    }

    // Checked before the body is read, so a flood of large saves never reaches memory.
    private int limited(String key, int max) {
        Rejected.unless(heavy.tryAcquire(key), Reason.TOO_MANY, "slow_down");
        return max;
    }
}
