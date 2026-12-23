package com.cubby.explox.service.social;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.AccountRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Each player's own choices about others: whom they block, whether they want chat at all, and offers of work. */
public final class SocialService {
    private static final int MAX_BLOCKED = 200;

    private final SocialStore store;
    private final AccountRepository accounts;

    public SocialService(SocialStore store, AccountRepository accounts) {
        this.store = store;
        this.accounts = accounts;
    }

    public JsonNode settings(String name) {
        ObjectNode answer = Json.object().put("ok", true).put("chat", !chatOff(name));
        ArrayNode blocked = answer.putArray("blocked");
        store.of(name).blocked().forEach(blocked::add);
        return answer;
    }

    public JsonNode setChat(String name, JsonNode body) {
        Rejected.unless(body.path("on").isBoolean(), Reason.INVALID);
        store.update(name, c -> c.put("chatOff", !body.get("on").asBoolean()));
        return settings(name);
    }

    /** Blocking also ends a friendship for good: after unblocking, both have to agree again. */
    public JsonNode setBlocked(String name, JsonNode body) {
        String other = Json.text(body, "name");
        Rejected.unless(!other.isEmpty() && other.length() <= 100 && !other.equals(name)
                && body.path("blocked").isBoolean(), Reason.INVALID);
        boolean block = body.get("blocked").asBoolean();
        store.update(name, c -> {
            ArrayNode left = Json.array();
            c.path("blocked").forEach(b -> {
                if (!b.asText().equals(other)) left.add(b);
            });
            if (block) left.add(other);
            Rejected.unless(left.size() <= MAX_BLOCKED, Reason.CONFLICT, "too many blocked");
            if (block) for (People list : People.values()) list.drop(c, other);
            return c.set("blocked", left);
        });
        if (block && store.of(other).has(People.FRIENDS, name)) {
            store.update(other, c -> {
                People.FRIENDS.drop(c, name);
                People.NEWS.drop(c, name);
                return null;
            });
        }
        return settings(name);
    }

    public boolean chatOff(String name) {
        return store.of(name).chatOff();
    }

    /** Whether others may offer this player work. Nobody may until the player has said so. */
    public boolean wantsJobs(String name) {
        return store.of(name).jobsOn();
    }

    public void setJobs(String name, boolean on) {
        store.update(name, c -> c.put("jobsOn", on));
    }

    /** Whether either of the two blocked the other. Then neither gets to see or reach the other. */
    public boolean apart(String one, String other) {
        return blocks(one, other) || blocks(other, one);
    }

    public boolean blocks(String name, String other) {
        return store.of(name).blocked().contains(other);
    }

    /** Refuses contact with somebody who does not exist or is kept apart; both look the same to who is asking. */
    public void requireReachable(String from, String to) {
        boolean exists = !to.isEmpty() && to.length() <= 100 && accounts.findWithoutSave(to).isPresent();
        // Asked in either case, so that the answer takes as long.
        boolean apart = apart(from, to);
        requireThat(exists && !apart);
    }

    /** The one answer for everybody who cannot be reached, whatever the reason. */
    public static void requireThat(boolean reachable) {
        Rejected.unless(reachable, Reason.NOT_FOUND, "cannot reach that player");
    }
}
