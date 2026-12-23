package com.cubby.explox.web;

import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.service.multiplayer.MultiplayerService;
import com.fasterxml.jackson.databind.JsonNode;

public final class MultiplayerRoutes implements Routes {
    private static final int SEND_BODY = 600_000;
    private static final String BASE = "/api/exworld/mp/";

    private final MultiplayerService rooms;

    public MultiplayerRoutes(MultiplayerService rooms) {
        this.rooms = rooms;
    }

    @Override
    public void register(Router r) {
        r.post(BASE + "pass", c -> Reply.ok(rooms.makePasses(c.json(Call.SMALL_BODY), c.client())));
        r.post(BASE + "host", c -> {
            JsonNode body = c.object();
            Rejected.unless(!body.isEmpty(), Reason.INVALID, "bad request");
            return Reply.ok(rooms.host(body));
        });
        r.get(BASE + "status", c -> Reply.ok(rooms.status(c.query("room"))));
        r.post(BASE + "open", c -> withRoom(c, Call.SMALL_BODY, (code, body) -> Reply.ok(rooms.setOpen(code, body))));
        r.post(BASE + "join", c -> withRoom(c, Call.SMALL_BODY, (code, body) -> Reply.ok(rooms.join(code, body))));
        r.post(BASE + "send", c -> withRoom(c, SEND_BODY, (code, body) -> {
            rooms.update(code, body);
            return Reply.done();
        }));
        r.post(BASE + "leave", c -> withRoom(c, Call.SMALL_BODY, (code, body) -> {
            rooms.leave(code, body);
            return Reply.done();
        }));
        r.get(BASE + "stream", this::stream);
        r.unknownUnder(BASE);
    }

    private interface RoomAction {
        Reply run(String code, JsonNode body);
    }

    private static Reply withRoom(Call c, int max, RoomAction action) {
        JsonNode body = c.object(max);
        String code = body.path("room").asText("");
        return action.run(code.isEmpty() ? c.query("room") : code, body);
    }

    private Reply stream(Call c) {
        String code = c.query("room");
        String pid = c.query("pid");
        String token = c.query("token");
        rooms.requirePlayer(code, pid, token);
        return new Reply.Live(events -> {
            rooms.listen(code, pid, token, events);
            try {
                events.pump();
            } finally {
                rooms.disconnected(code, pid, events);
            }
        });
    }
}
