package com.cubby.explox.service.live;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.PublicText;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.service.social.SocialService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.util.function.Predicate;

/** Who is playing Explox, who is on which EXGUN map, and minigame states. */
public final class PresenceService {
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private static final int CAPACITY = 1_000;
    private static final int MAX_CHARS = 16_000;

    private final PublicText publicText;
    private final SocialService social;
    private final Clock clock;
    private final LiveBoard<ObjectNode> explox;
    private final LiveBoard<ObjectNode> exgun;
    private final LiveBoard<ObjectNode> minigames;

    public PresenceService(PublicText publicText, SocialService social, Clock clock) {
        this.publicText = publicText;
        this.social = social;
        this.clock = clock;
        this.explox = new LiveBoard<>(clock, TIMEOUT, CAPACITY);
        this.exgun = new LiveBoard<>(clock, TIMEOUT, CAPACITY);
        this.minigames = new LiveBoard<>(clock, TIMEOUT, CAPACITY);
    }

    public void arrive(JsonNode body) {
        store(explox, body, "name");
    }

    /** A signed-in player's game says where they are. It cannot speak for anybody else. */
    public void arriveAs(String player, JsonNode body) {
        arrive(as(player, body));
    }

    public void arriveExgunAs(String player, JsonNode body) {
        arriveExgun(as(player, body));
    }

    public void playingAs(String player, JsonNode body) {
        playing(as(player, body));
    }

    private JsonNode as(String player, JsonNode body) {
        Rejected.unless(Json.write(body).length() <= MAX_CHARS, Reason.INVALID);
        return ((ObjectNode) publicText.clean(body)).put("name", player);
    }

    public JsonNode players(String exclude) {
        return players(name -> !name.equals(exclude));
    }

    /** Everybody else, without those the player is kept apart from. They are missing, as if they were not playing. */
    public JsonNode playersSeenBy(String player) {
        return players(name -> !name.equals(player) && !social.apart(player, name));
    }

    private JsonNode players(Predicate<String> shown) {
        ArrayNode list = Json.array();
        explox.live().forEach(e -> {
            if (shown.test(e.getKey())) list.add(e.getValue());
        });
        return list;
    }

    public void arriveExgun(JsonNode body) {
        store(exgun, body, "name", "mapId");
    }

    public JsonNode exgunPlayers(String mapId, String exclude) {
        ArrayNode list = Json.array();
        exgun.live().forEach(e -> {
            boolean onMap = mapId == null || mapId.isEmpty() || e.getValue().path("mapId").asText().equals(mapId);
            if (onMap && !e.getKey().equals(exclude)) list.add(e.getValue());
        });
        return list;
    }

    public void playing(JsonNode body) {
        store(minigames, body, "name", "game");
    }

    public JsonNode minigamePlayers(String game, String exclude) {
        return minigamePlayers(game, name -> !name.equals(exclude));
    }

    public JsonNode minigamePlayersSeenBy(String player, String game, String exclude) {
        return minigamePlayers(game, name -> !name.equals(exclude) && !social.apart(player, name));
    }

    private JsonNode minigamePlayers(String game, Predicate<String> shown) {
        ArrayNode list = Json.array();
        minigames.live().forEach(e -> {
            JsonNode entry = e.getValue();
            boolean wanted = game == null || game.isEmpty() || entry.path("game").asText().equals(game);
            if (wanted && shown.test(e.getKey())) {
                ObjectNode row = list.addObject().put("name", e.getKey());
                row.set("game", entry.get("game"));
                if (entry.has("data")) row.set("data", entry.get("data"));
            }
        });
        return list;
    }

    private void store(LiveBoard<ObjectNode> board, JsonNode body, String... required) {
        for (String field : required) Rejected.unless(Json.truthy(body.get(field)), Reason.INVALID);
        String name = Json.text(body, "name");
        Rejected.unless(body.isObject() && !name.isEmpty() && name.length() <= 100
                && Json.write(body).length() <= MAX_CHARS, Reason.INVALID);
        ObjectNode entry = body.deepCopy();
        entry.put("lastSeen", clock.millis() / 1000);
        Rejected.unless(board.put(name, entry), Reason.UNAVAILABLE, "busy");
    }
}
