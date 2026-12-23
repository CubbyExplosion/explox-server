package com.cubby.explox.web;

import com.cubby.explox.domain.Json;
import com.cubby.explox.service.account.LegacyAccounts;
import com.cubby.explox.service.world.BossService;
import com.cubby.explox.service.world.DeathDropService;
import com.cubby.explox.service.world.PropertyService;
import com.cubby.explox.service.world.RaidBossService;
import com.cubby.explox.service.world.TerritoryService;

/** The shared world as anybody may see it, and the old games' ways of changing it. */
public final class WorldRoutes implements Routes {
    private final PropertyService property;
    private final TerritoryService territories;
    private final BossService bosses;
    private final DeathDropService drops;
    private final LegacyAccounts accounts;
    private final RaidBossService raid;

    public WorldRoutes(PropertyService property, TerritoryService territories, BossService bosses,
                       DeathDropService drops, RaidBossService raid, LegacyAccounts accounts) {
        this.property = property;
        this.territories = territories;
        this.bosses = bosses;
        this.drops = drops;
        this.accounts = accounts;
        this.raid = raid;
    }

    @Override
    public void register(Router r) {
        r.get("/api/land", c -> Reply.ok(property.land()));
        r.oldPost("/api/land", c -> {
            var body = c.object();
            accounts.requireUnprotected(Json.text(property.land(), Json.text(body, "lotId")));
            accounts.requireUnprotected(Json.text(body, "owner"));
            property.setLand(body);
            return Reply.done();
        });
        r.get("/api/shops", c -> Reply.ok(property.shops()));
        r.oldPost("/api/shops", c -> {
            var body = c.object();
            accounts.requireUnprotected(Json.text(body, "owner"));
            property.setShop(body);
            return Reply.done();
        });
        r.get("/api/territories", c -> Reply.ok(territories.all()));
        r.oldPost("/api/territories/hit", c -> Reply.ok(territories.hit(c.object())));
        r.get("/api/bosses", c -> Reply.ok(bosses.all()));
        r.oldPost("/api/bosses/hit", c -> Reply.ok(bosses.hit(c.object())));
        r.oldGet("/api/deathdrops", c -> Reply.ok(drops.all()));
        r.oldPost("/api/deathdrops", c -> {
            drops.drop(c.object());
            return Reply.done();
        });
        r.oldPost("/api/deathdrops/claim", c -> Reply.ok(drops.claim(c.object())));
        // The stock market is gone. Without prices the old game can neither buy nor sell.
        r.get("/api/stocks", c -> Reply.ok(Json.object()));
        r.get("/api/exworld/boss", c -> Reply.ok(raid.state()));
        r.post("/api/exworld/boss/hit", c -> Reply.ok(raid.hit(c::object, c.client())));
    }
}
