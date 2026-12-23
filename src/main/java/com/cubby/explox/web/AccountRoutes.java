package com.cubby.explox.web;

import com.cubby.explox.domain.Json;
import com.cubby.explox.service.account.AccountService;
import com.cubby.explox.service.account.AnimatorService;
import com.cubby.explox.service.account.EntitlementService;
import com.cubby.explox.service.account.LeaderboardService;
import com.cubby.explox.service.account.LegacyAccounts;

/** The old games' accounts, saves, animator projects and purchases, and the public records. */
public final class AccountRoutes implements Routes {
    private static final int SAVE_BODY = 8 * 1024 * 1024;
    private static final int PROJECT_BODY = 15 * 1024 * 1024;

    /** One game's accounts as the old games use them. */
    public record OldRealm(LegacyAccounts accounts, AccountService saves) {}

    private final OldRealm explox;
    private final OldRealm exgun;
    private final LeaderboardService records;
    private final AnimatorService animator;
    private final EntitlementService entitlements;

    public AccountRoutes(OldRealm explox, OldRealm exgun, LeaderboardService records, AnimatorService animator,
                         EntitlementService entitlements) {
        this.explox = explox;
        this.exgun = exgun;
        this.records = records;
        this.animator = animator;
        this.entitlements = entitlements;
    }

    @Override
    public void register(Router router) {
        accounts(router, "/api/", explox);
        accounts(router, "/api/exgun/", exgun);
        router.oldGet("/api/users", c -> Reply.ok(records.users()));
        router.get("/api/v2/players/count", c -> Reply.ok(records.count()));
        router.get("/api/leaderboard", c -> Reply.ok(records.leaderboard()));
        router.oldUnder("/api/animator/", this::animator);
        router.oldUnder("/api/entitlements/", this::entitlements);
    }

    private static void accounts(Router router, String base, OldRealm realm) {
        router.oldPost(base + "signup", c -> {
            realm.accounts().signUp(c.object());
            return Reply.done();
        });
        router.oldPost(base + "login",
                c -> Reply.ok(Json.object().put("ok", realm.accounts().logIn(c.object(), c.client()))));
        router.oldUnder(base + "user/", c -> {
            // Online accounts can never be deleted: the request might not come from their owner.
            if (c.method().equals("DELETE")) return Reply.status(403, Json.object().put("ok", false)
                    .put("error", "online accounts cannot be deleted"));
            String name = named(realm.accounts(), c.rest());
            return switch (c.method()) {
                case "GET" -> realm.saves().load(name).map(Reply::ok).orElseGet(Router::notFound);
                case "POST" -> {
                    realm.saves().save(name, c.json(SAVE_BODY));
                    yield Reply.done();
                }
                default -> Router.notFound();
            };
        });
    }

    private Reply animator(Call c) {
        String name = named(explox.accounts(), c.rest());
        return switch (c.method()) {
            case "GET" -> Reply.ok(animator.load(name));
            case "POST" -> {
                animator.save(name, c.json(PROJECT_BODY));
                yield Reply.done();
            }
            default -> Router.notFound();
        };
    }

    private Reply entitlements(Call c) {
        String[] parts = c.rest().split("/", -1);
        String name = named(explox.accounts(), parts[0]);
        boolean claim = parts.length > 1 && parts[1].equals("claim");
        if (c.method().equals("GET") && !claim) return Reply.ok(entitlements.of(name));
        if (c.method().equals("POST") && claim) return Reply.ok(entitlements.claim(name));
        return Router.notFound();
    }

    /** The account in the address, unless a real sign-in protects it. */
    private static String named(LegacyAccounts accounts, String segment) {
        String name = Call.decodeSegment(segment);
        accounts.requireUnprotected(name);
        return name;
    }
}
