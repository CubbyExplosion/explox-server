package com.cubby.explox.service.multiplayer;

import com.cubby.explox.domain.Json;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.Map;

/** One Exworld server. All access is guarded by {@link MultiplayerService}. */
final class Room {
    static final int MAX_PLAYERS = 8;
    static final int MAX_EDITS = 300_000;

    static final class Player {
        final String name;
        final String token;
        RoomListener listener;
        ArrayNode position;
        /** Since when there has been no live connection. */
        long silentSince;

        Player(String name, String token, long now) {
            this.name = name;
            this.token = token;
            this.silentSince = now;
        }
    }

    private record Block(int x, int y, int z) {}

    final String id;
    final String pass;
    final long expires;
    final String hostId;
    final ObjectNode world;
    final Map<String, Player> players = new LinkedHashMap<>();
    private final Map<Block, Integer> edits = new LinkedHashMap<>();
    boolean open;
    long lastActivity;

    Room(String id, String pass, long expires, String hostId, ObjectNode world, long now) {
        this.id = id;
        this.pass = pass;
        this.expires = expires;
        this.hostId = hostId;
        this.world = world;
        this.lastActivity = now;
    }

    Player host() {
        return players.get(hostId);
    }

    /** False when the room has no space for another changed block. */
    boolean edit(int x, int y, int z, int block) {
        Block at = new Block(x, y, z);
        if (edits.size() >= MAX_EDITS && !edits.containsKey(at)) return false;
        edits.put(at, block);
        return true;
    }

    /** x, y, z, block repeated. */
    ArrayNode flatEdits() {
        ArrayNode out = Json.array();
        edits.forEach((b, v) -> out.add(b.x()).add(b.y()).add(b.z()).add(v.intValue()));
        return out;
    }

    ArrayNode roster() {
        ArrayNode out = Json.array();
        players.forEach((pid, p) -> out.addObject().put("pid", pid).put("name", p.name));
        return out;
    }

    void broadcast(String event, Object data, String except) {
        String json = Json.write(data);
        players.forEach((pid, p) -> {
            if (p.listener != null && !pid.equals(except)) p.listener.send(event, json);
        });
    }
}
