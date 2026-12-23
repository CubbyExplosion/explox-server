package com.cubby.explox.web;

import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.service.contact.ContactService;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Optional;

public final class ContactRoutes implements Routes {
    private static final int MESSAGE_BODY = 5 * 1024 * 1024;

    private final ContactService contact;

    public ContactRoutes(ContactService contact) {
        this.contact = contact;
    }

    @Override
    public void register(Router r) {
        r.post("/api/contact", c -> Reply.ok(contact.send(() -> message(c), c.client())));
        r.get("/api/contact/public", c -> Reply.ok(contact.wall()));
        r.post("/api/contact/replies", c -> Reply.ok(contact.repliesFor(c.object())));
        r.post("/api/contact/inbox", c -> Reply.ok(contact.inbox(c.object(), c.client())));
        r.post("/api/contact/visibility", c -> Reply.ok(contact.setVisibility(c.object(), c.client())));
        r.post("/api/contact/reply", c -> Reply.ok(contact.reply(c.object(), c.client())));
        r.post("/api/contact/delete", c -> {
            contact.delete(c.object(), c.client());
            return Reply.done();
        });
    }

    private static Optional<JsonNode> message(Call c) {
        try {
            return c.json(MESSAGE_BODY).filter(JsonNode::isObject);
        } catch (Rejected tooLarge) {
            if (tooLarge.reason() != Reason.TOO_LARGE) throw tooLarge;
            return Optional.empty();
        }
    }
}
