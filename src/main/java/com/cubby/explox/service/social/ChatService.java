package com.cubby.explox.service.social;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** The public game chat. {@link TalkRules} filters and limits it, so a changed game cannot skip either. */
public final class ChatService {
    static final int KEPT = 100;
    private static final int MAX_NAME = 24;
    private static final String DOC = "chat";

    private final WorldRepository world;
    private final TalkRules talk;
    private final SocialService social;
    private final ModerationService moderation;

    public ChatService(WorldRepository world, TalkRules talk, SocialService social, ModerationService moderation) {
        this.world = world;
        this.talk = talk;
        this.social = social;
        this.moderation = moderation;
    }

    /** A signed-in player speaks. */
    public void say(String name, JsonNode body, String client) {
        world.append(DOC, talk.written(name, body, client), KEPT);
    }

    /** What a signed-in player sees: nothing while they have chat off, and nobody they are kept apart from. */
    public JsonNode readBy(String name, double since) {
        ArrayNode out = Json.array();
        if (!talk.listens(name)) return out;
        newer(since).forEach(m -> {
            if (!social.apart(name, m.path("from").asText())) out.add(m);
        });
        return out;
    }

    public JsonNode report(String name, JsonNode body) {
        String id = Json.text(body, "id");
        for (JsonNode m : newer(0)) {
            if (!id.isEmpty() && m.path("id").asText().equals(id)) {
                if (moderation.report(name, m, Json.text(body, "reason"))) remove(id);
                return Json.object().put("ok", true);
            }
        }
        throw new Rejected(Reason.NOT_FOUND, "that message is gone");
    }

    public void remove(String id) {
        world.compute(DOC, null, old -> {
            if (old == null) return Change.keep(null);
            ArrayNode left = Json.array();
            old.forEach(m -> {
                if (!m.path("id").asText().equals(id)) left.add(m);
            });
            return Change.put(left, null);
        });
    }

    /** The old game's chat, where the sender is whoever the game says. */
    public void postUnproven(JsonNode body, String client) {
        talk.requireOpen();
        Rejected.unless(Json.truthy(body.get("from")) && Json.truthy(body.get("text")), Reason.INVALID);
        String from = TalkRules.cut(Json.text(body, "from"), MAX_NAME);
        String text = TalkRules.cut(Json.text(body, "text"), TalkRules.MAX_TEXT);
        Rejected.unless(!from.isEmpty() && !text.isEmpty(), Reason.INVALID);
        world.append(DOC, talk.line(from, talk.cleanName(from), text, client), KEPT);
    }

    public JsonNode sinceForOldGame(double since) {
        ArrayNode out = Json.array();
        if (talk.open()) newer(since).forEach(m -> out.add(((ObjectNode) m).without("id")));
        return out;
    }

    private ArrayNode newer(double since) {
        ArrayNode out = Json.array();
        world.read(DOC).ifPresent(all -> all.forEach(m -> {
            if (m.path("ts").asDouble() > since) out.add(m);
        }));
        return out;
    }
}
