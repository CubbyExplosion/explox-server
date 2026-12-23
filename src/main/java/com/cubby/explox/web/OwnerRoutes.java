package com.cubby.explox.web;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.service.access.SecretGate;
import com.cubby.explox.service.account.SignInService;
import com.cubby.explox.service.friends.MessageService;
import com.cubby.explox.service.social.ChatService;
import com.cubby.explox.service.social.ModerationService;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.function.Function;

/** What only the owner may do, with the same key as the contact inbox. The key travels in the body, never in the address. */
public final class OwnerRoutes implements Routes {
    private static final String BASE = "/api/v2/owner/";

    private final SecretGate owner;
    private final ModerationService moderation;
    private final ChatService chat;
    private final MessageService messages;
    private final SignInService explox;
    private final SignInService exgun;

    public OwnerRoutes(SecretGate owner, ModerationService moderation, ChatService chat, MessageService messages,
                       SignInService explox, SignInService exgun) {
        this.owner = owner;
        this.moderation = moderation;
        this.chat = chat;
        this.messages = messages;
        this.explox = explox;
        this.exgun = exgun;
    }

    @Override
    public void register(Router r) {
        post(r, "reports", b -> Reply.ok(moderation.reports()));
        post(r, "reports/close", b -> {
            String id = Json.text(b, "id");
            if (Json.truthy(b.get("remove"))) {
                chat.remove(id);
                messages.remove(moderation.reported(id));
            }
            moderation.close(id);
            return Reply.done();
        });
        post(r, "mute", b -> {
            moderation.mute(Json.text(b, "name"), Json.number(b, "hours", -1));
            return Reply.done();
        });
        post(r, "password", b -> {
            accounts(Json.text(b, "game")).resetPassword(Json.text(b, "name"), Json.text(b, "newPassword"));
            return Reply.done();
        });
    }

    private void post(Router r, String path, Function<JsonNode, Reply> endpoint) {
        r.post(BASE + path, c -> {
            JsonNode body = c.object();
            owner.require(body.path("key"), c.client());
            return endpoint.apply(body);
        });
    }

    private SignInService accounts(String game) {
        return switch (game) {
            case "", "explox" -> explox;
            case "exgun" -> exgun;
            default -> throw new Rejected(Reason.INVALID, "unknown game");
        };
    }
}
