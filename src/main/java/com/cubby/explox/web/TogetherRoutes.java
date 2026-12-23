package com.cubby.explox.web;

import com.cubby.explox.domain.Json;
import com.cubby.explox.service.account.SessionService;
import com.cubby.explox.service.duel.DuelService;
import com.cubby.explox.service.live.EventService;
import com.cubby.explox.service.live.PostOffice;
import com.cubby.explox.service.live.PresenceService;
import com.cubby.explox.service.social.ChatService;
import com.cubby.explox.service.social.SocialService;
import com.cubby.explox.service.world.FortService;
import com.cubby.explox.service.world.LandMarketService;
import com.cubby.explox.service.world.PropertyService;
import com.cubby.explox.service.world.WorldRules;
import com.fasterxml.jackson.databind.JsonNode;

/** Version 2: everything signed-in players do with or to each other. The name shown is always the account's own. */
public final class TogetherRoutes implements Routes {
    public record Live(PresenceService presence, PostOffice mail, EventService events, DuelService duels) {}

    public record Social(ChatService chat, SocialService choices) {}

    public record World(PropertyService property, WorldRules rules, FortService forts, LandMarketService market) {}

    private final SessionService explox;
    private final SessionService exgun;
    private final Live live;
    private final Social social;
    private final World world;

    public TogetherRoutes(SessionService explox, SessionService exgun, Live live, Social social, World world) {
        this.explox = explox;
        this.exgun = exgun;
        this.live = live;
        this.social = social;
        this.world = world;
    }

    @Override
    public void register(Router r) {
        SignedIn me = new SignedIn(r, PlayerRoutes.EXPLOX, explox);
        me.post("presence", (c, name) -> {
            live.presence().arriveAs(name, c.object());
            return Reply.done();
        });
        me.get("presence", (c, name) -> Reply.ok(live.presence().playersSeenBy(name)));
        me.post("minigame", (c, name) -> {
            live.presence().playingAs(name, c.object());
            return Reply.done();
        });
        me.get("minigame", (c, name) -> Reply.ok(live.presence().minigamePlayersSeenBy(name,
                c.query("game"), c.query("exclude"))));
        me.post("mail", (c, name) -> {
            live.mail().send(name, c.object());
            return Reply.done();
        });
        me.get("mail", (c, name) -> Reply.ok(live.mail().collect(name)));
        me.post("gifts", (c, name) -> Reply.ok(live.mail().gift(name, c.object())));
        me.post("event", (c, name) -> Reply.ok(live.events().startAs(name, c.object())));

        me.get("duels", (c, name) -> Reply.ok(live.duels().state(name)));
        me.post("duels/challenge", (c, name) -> Reply.ok(live.duels().challenge(name, Json.text(c.object(), "to"))));
        me.post("duels/answer", (c, name) -> {
            JsonNode body = c.object();
            return Reply.ok(live.duels().answer(name, Json.text(body, "to"), Json.truthy(body.get("yes"))));
        });
        me.post("duels/hit", (c, name) -> Reply.ok(live.duels().hit(name, c.object())));
        me.post("duels/end", (c, name) -> Reply.ok(live.duels().giveUp(name)));

        me.post("chat", (c, name) -> {
            social.chat().say(name, c.object(), c.client());
            return Reply.done();
        });
        me.get("chat", (c, name) -> Reply.ok(social.chat().readBy(name, c.number("since"))));
        me.post("chat/report", (c, name) -> Reply.ok(social.chat().report(name, c.object())));
        me.get("social", (c, name) -> Reply.ok(social.choices().settings(name)));
        me.post("social/chat", (c, name) -> Reply.ok(social.choices().setChat(name, c.object())));
        me.post("social/block", (c, name) -> Reply.ok(social.choices().setBlocked(name, c.object())));

        me.post("land", (c, name) -> {
            world.property().keepLand(name, c.object());
            return Reply.done();
        });
        me.get("land/market", (c, name) -> Reply.ok(world.market().view(name)));
        me.post("land/buy", (c, name) -> Reply.ok(world.market().buy(name, c.object())));
        me.post("land/sell", (c, name) -> Reply.ok(world.market().offer(name, c.object())));
        me.post("land/unsell", (c, name) -> Reply.ok(world.market().withdraw(name, c.object())));
        me.post("shops", (c, name) -> {
            world.property().openShop(name, c.object());
            return Reply.done();
        });
        me.post("bosses/hit", (c, name) -> Reply.ok(world.rules().hitBoss(name, c.object())));
        r.get(PlayerRoutes.EXPLOX + "bosses", c -> Reply.ok(world.rules().bosses()));
        r.get(PlayerRoutes.EXPLOX + "forts", c -> Reply.ok(world.forts().all()));
        me.post("forts/hit", (c, name) -> Reply.ok(world.forts().hit(name, c.object())));
        me.post("territories/hit", (c, name) -> Reply.ok(world.rules().hitTerritory(name, c.object())));

        SignedIn exgunMe = new SignedIn(r, PlayerRoutes.EXGUN, exgun);
        exgunMe.post("presence", (c, name) -> {
            live.presence().arriveExgunAs(name, c.object());
            return Reply.done();
        });
        exgunMe.get("presence", (c, name) -> Reply.ok(live.presence().exgunPlayers(c.query("mapId"), name)));
    }
}
