package com.cubby.explox.web;

import com.cubby.explox.domain.Json;
import com.cubby.explox.service.account.LegacyAccounts;
import com.cubby.explox.service.live.EventService;
import com.cubby.explox.service.live.MailboxService;
import com.cubby.explox.service.live.PresenceService;
import com.cubby.explox.service.social.ChatService;
import com.cubby.explox.service.social.OsRoomService;
import com.fasterxml.jackson.databind.JsonNode;

/** Who is here, mail, chat, world events and friend rooms. */
public final class LiveRoutes implements Routes {
    private final PresenceService presence;
    private final MailboxService mail;
    private final EventService events;
    private final ChatService chat;
    private final OsRoomService rooms;
    private final LegacyAccounts exploxAccounts;
    private final LegacyAccounts exgunAccounts;

    public LiveRoutes(PresenceService presence, MailboxService mail, EventService events, ChatService chat,
                      OsRoomService rooms, LegacyAccounts exploxAccounts, LegacyAccounts exgunAccounts) {
        this.presence = presence;
        this.mail = mail;
        this.events = events;
        this.chat = chat;
        this.rooms = rooms;
        this.exploxAccounts = exploxAccounts;
        this.exgunAccounts = exgunAccounts;
    }

    @Override
    public void register(Router r) {
        r.get("/api/health", c -> Reply.done());
        r.oldPost("/api/presence", c -> {
            presence.arrive(unprotected(c.object(), "name", exploxAccounts));
            return Reply.done();
        });
        r.oldGet("/api/presence", c -> Reply.ok(presence.players(c.query("exclude"))));
        r.oldPost("/api/exgun/presence", c -> {
            presence.arriveExgun(unprotected(c.object(), "name", exgunAccounts));
            return Reply.done();
        });
        r.oldGet("/api/exgun/presence", c -> Reply.ok(presence.exgunPlayers(c.query("mapId"), c.query("exclude"))));
        r.oldPost("/api/minigame", c -> {
            presence.playing(unprotected(c.object(), "name", exploxAccounts));
            return Reply.done();
        });
        r.oldGet("/api/minigame", c -> Reply.ok(presence.minigamePlayers(c.query("game"), c.query("exclude"))));
        r.oldPost("/api/mailbox", c -> {
            JsonNode body = unprotected(c.object(), "from", exploxAccounts);
            mail.sendUnproven(unprotected(body, "to", exploxAccounts));
            return Reply.done();
        });
        r.oldGet("/api/mailbox", c -> {
            exploxAccounts.requireUnprotected(c.query("for"));
            return Reply.ok(mail.collect(c.query("for")));
        });
        r.oldPost("/api/event", c -> Reply.ok(events.start(c.object())));
        r.get("/api/event", c -> Reply.ok(events.current()));
        r.oldPost("/api/chat", c -> {
            chat.postUnproven(unprotected(c.object(), "from", exploxAccounts), c.client());
            return Reply.done();
        });
        r.oldGet("/api/chat", c -> Reply.ok(chat.sinceForOldGame(c.number("since"))));
        r.post("/api/os/room", c -> Reply.ok(rooms.visit(c.object(), c.client())));
    }

    /** Nobody may speak as, or write to, an account that has a real sign-in now. */
    private static JsonNode unprotected(JsonNode body, String field, LegacyAccounts accounts) {
        accounts.requireUnprotected(Json.text(body, field));
        return body;
    }
}
