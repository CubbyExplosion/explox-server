package com.cubby.explox.service.friends;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.MailKind;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.WorldRepository;
import com.cubby.explox.service.social.ModerationService;
import com.cubby.explox.service.social.People;
import com.cubby.explox.service.social.SocialService;
import com.cubby.explox.service.social.SocialStore;
import com.cubby.explox.service.social.TalkRules;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;

/** Written messages between two friends. The same rules as the public chat, see {@link TalkRules}. */
public final class MessageService {
    /** On a reported message: only who wrote it still sees it, and is not told. */
    private static final String REPORTED = "reported";

    private final MessageShelf shelf;
    private final FriendService friends;
    private final SocialStore store;
    private final TalkRules talk;
    private final ModerationService moderation;
    private final Bell bell;
    private final Clock clock;

    public MessageService(WorldRepository world, FriendService friends, SocialStore store, TalkRules talk,
                          ModerationService moderation, Bell bell, Clock clock) {
        this.shelf = new MessageShelf(world, clock);
        this.friends = friends;
        this.store = store;
        this.talk = talk;
        this.moderation = moderation;
        this.bell = bell;
        this.clock = clock;
    }

    /** Answers with the message as the friend will see it. Whether they have chat off is not said. */
    public JsonNode send(String name, JsonNode body, String client) {
        String to = Json.text(body, "to");
        talk.requireMayTalk(name);
        SocialService.requireThat(friends.friends(name, to));
        ObjectNode message = talk.written(name, body, client);
        shelf.add(name, to, message);
        if (!store.of(to).has(People.NEWS, name)) {
            store.update(to, c -> {
                People.NEWS.put(c, name, clock.millis());
                return null;
            });
            bell.ring(to, MailKind.FRIEND_MESSAGE, name);
        }
        return Json.object().put("ok", true).set("message", message);
    }

    /** What the two wrote after that moment, oldest first: nothing while this player has chat off. */
    public JsonNode read(String name, String friend, double since) {
        ArrayNode out = Json.array();
        if (!talk.listens(name)) return out;
        String with = friend == null ? "" : friend;
        SocialService.requireThat(friends.friends(name, with));
        // Before reading, so that what arrives in between counts as new.
        if (store.of(name).has(People.NEWS, with)) {
            store.update(name, c -> {
                People.NEWS.drop(c, with);
                return null;
            });
        }
        for (JsonNode m : shelf.all(name, with)) {
            boolean shown = !m.path(REPORTED).asBoolean() || m.path("from").asText().equals(name);
            if (shown && m.path("ts").asDouble() > since) out.add(((ObjectNode) m).without(REPORTED));
        }
        return out;
    }

    /** Also possible after blocking or ending the friendship. One report is enough to hide it: nobody else reads it. */
    public JsonNode report(String name, JsonNode body) {
        String from = Json.text(body, "with");
        String id = Json.text(body, "id");
        JsonNode message = shelf.all(name, from).stream().filter(m -> !id.isEmpty() && m.path("id").asText().equals(id)
                && m.path("from").asText().equals(from) && !from.equals(name)).findFirst()
                .orElseThrow(() -> new Rejected(Reason.NOT_FOUND, "that message is gone"));
        ObjectNode copy = message.deepCopy();
        copy.put("to", name).remove(REPORTED);
        moderation.report(name, copy, Json.text(body, "reason"));
        shelf.change(name, from, id, m -> m.put(REPORTED, true));
        return Json.object().put("ok", true);
    }

    /** The owner takes a reported message away from both. Does nothing for one of the public chat. */
    public void remove(JsonNode reported) {
        if (reported.has("to")) {
            shelf.remove(Json.text(reported, "from"), Json.text(reported, "to"), Json.text(reported, "id"));
        }
    }

    /** Throws old messages away. Called every now and then. */
    public void sweep() {
        shelf.sweep();
    }
}
