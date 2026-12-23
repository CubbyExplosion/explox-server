package com.cubby.explox.web;

import com.cubby.explox.service.account.SessionService;
import com.cubby.explox.service.friends.FriendService;
import com.cubby.explox.service.friends.MessageService;

/** Version 2: becoming friends, and writing to friends. */
public final class FriendRoutes implements Routes {
    private final SessionService explox;
    private final FriendService friends;
    private final MessageService messages;

    public FriendRoutes(SessionService explox, FriendService friends, MessageService messages) {
        this.explox = explox;
        this.friends = friends;
        this.messages = messages;
    }

    @Override
    public void register(Router r) {
        SignedIn me = new SignedIn(r, PlayerRoutes.EXPLOX, explox);
        me.get("friends", (c, name) -> Reply.ok(friends.view(name)));
        me.post("friends/ask", (c, name) -> Reply.ok(friends.ask(name, c.object())));
        me.post("friends/answer", (c, name) -> Reply.ok(friends.answer(name, c.object())));
        me.post("friends/end", (c, name) -> Reply.ok(friends.end(name, c.object())));
        me.get("messages", (c, name) -> Reply.ok(messages.read(name, c.query("with"), c.number("since"))));
        me.post("messages", (c, name) -> Reply.ok(messages.send(name, c.object(), c.client())));
        me.post("messages/report", (c, name) -> Reply.ok(messages.report(name, c.object())));
    }
}
