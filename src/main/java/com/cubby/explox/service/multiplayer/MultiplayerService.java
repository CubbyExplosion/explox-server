package com.cubby.explox.service.multiplayer;

import com.cubby.explox.domain.ChatFilter;
import com.cubby.explox.domain.Codes;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.domain.Secrets;
import com.cubby.explox.service.access.SecretGate;
import com.cubby.explox.service.shop.ServerPasses;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Exworld multiplayer rooms. Hosting needs a pass; friends join free when the host allows it. Rooms live in
 * memory and vanish on a restart. Every public method holds the one lock; listeners never block.
 */
public final class MultiplayerService {
    private static final long HOST_AWAY_MS = 3 * 60_000;
    private static final long IDLE_MS = 15 * 60_000;
    private static final long UNCONNECTED_MS = 60_000;
    private static final int MAX_ROOMS = 100;
    private static final int MAX_EDITS_PER_SEND = 3_000;

    private final Map<String, Room> rooms = new LinkedHashMap<>();
    private final ServerPasses passes;
    private final ChatFilter filter;
    private final Codes codes;
    private final SecretGate owner;
    private final boolean chatOpen;
    private final Clock clock;

    public MultiplayerService(ServerPasses passes, ChatFilter filter, Codes codes, SecretGate owner,
                              boolean chatOpen, Clock clock) {
        this.passes = passes;
        this.filter = filter;
        this.codes = codes;
        this.owner = owner;
        this.chatOpen = chatOpen;
        this.clock = clock;
    }

    /** The owner makes passes by hand for people who paid. */
    public JsonNode makePasses(Optional<JsonNode> body, String client) {
        JsonNode b = body.orElseGet(Json::object);
        owner.require(b.path("adminSecret"), client);
        long days = clamp((long) Math.floor(Json.number(b, "days", 0)), 30, 366);
        long count = clamp((long) Math.floor(Json.number(b, "count", 0)), 1, 20);
        ObjectNode out = Json.object().put("ok", true).put("days", days);
        ArrayNode made = out.putArray("passes");
        for (int i = 0; i < count; i++) {
            String code = codes.prefixed("EXP");
            ObjectNode entry = Json.object().put("days", days).putNull("expires")
                    .put("note", clean(Json.text(b, "note"), 40)).put("made", clock.millis());
            passes.put(ServerPasses.PASSES, code, entry);
            made.add(code);
        }
        return out;
    }

    public JsonNode host(JsonNode body) {
        String pass = Json.text(body, "pass").strip().toUpperCase(Locale.ROOT);
        // Looked up outside the lock: it may ask the payment service, which can be slow.
        JsonNode entry = passes.find(ServerPasses.PASSES, pass);
        Rejected.unless(entry != null, Reason.FORBIDDEN, "That server pass is not valid.");
        long days = entry.path("days").asLong(31);
        long expires = passes.startClock(pass, days);
        Rejected.unless(clock.millis() <= expires, Reason.FORBIDDEN,
                "That server pass has run out. Get a new one to keep hosting.");
        return openRoom(body, pass, expires);
    }

    private synchronized JsonNode openRoom(JsonNode body, String pass, long expires) {
        List.copyOf(rooms.values()).stream().filter(r -> r.pass.equals(pass))
                .forEach(r -> close(r, "The host started a new server"));
        Rejected.unless(rooms.size() < MAX_ROOMS, Reason.UNAVAILABLE, "The servers are full. Try again later.");
        String id;
        do {
            id = codes.six();
        } while (rooms.containsKey(id));
        long now = clock.millis();
        String hostId = "p" + codes.hex(3);
        String token = codes.hex(16);
        Room room = new Room(id, pass, expires, hostId, worldSettings(body.path("world")), now);
        room.players.put(hostId, new Room.Player(name(body, "Host", 20), token, now));
        rooms.put(id, room);
        return Json.object().put("ok", true).put("room", id).put("pid", hostId).put("token", token)
                .put("expires", expires).put("max", Room.MAX_PLAYERS);
    }

    public synchronized JsonNode status(String code) {
        Room r = room(code);
        ObjectNode out = Json.object().put("ok", true).put("exists", r != null);
        if (r == null) return out;
        return out.put("open", r.open).put("host", r.host().name).put("players", r.players.size())
                .put("max", Room.MAX_PLAYERS);
    }

    public synchronized JsonNode setOpen(String code, JsonNode body) {
        Room r = room(code);
        Rejected.unless(r != null && player(r, body) != null && Json.text(body, "pid").equals(r.hostId),
                Reason.FORBIDDEN);
        r.open = Json.truthy(body.get("open"));
        r.lastActivity = clock.millis();
        r.broadcast("open", Json.object().put("open", r.open), null);
        return Json.object().put("ok", true).put("open", r.open);
    }

    public synchronized JsonNode join(String code, JsonNode body) {
        Room r = room(code);
        Rejected.unless(r != null, Reason.NOT_FOUND, "No server with that code.");
        Rejected.unless(r.open, Reason.FORBIDDEN, "That server is not open to friends right now.");
        Rejected.unless(r.players.size() < Room.MAX_PLAYERS, Reason.FORBIDDEN, "That server is full.");
        String pid = "p" + codes.hex(3);
        String token = codes.hex(16);
        r.players.put(pid, new Room.Player(name(body, "Friend", 16), token, clock.millis()));
        r.lastActivity = clock.millis();
        ObjectNode out = Json.object().put("ok", true).put("pid", pid).put("token", token);
        out.set("world", r.world);
        out.put("host", r.host().name);
        out.set("edits", r.flatEdits());
        out.set("players", r.roster());
        return out;
    }

    /** Whether these are a player's id and secret, checked before a stream is opened. */
    public synchronized void requirePlayer(String code, String pid, String token) {
        Room r = room(code);
        Rejected.unless(r != null && player(r, pid, token) != null, Reason.FORBIDDEN);
    }

    /** Attaches a live connection, replacing any older one. */
    public synchronized void listen(String code, String pid, String token, RoomListener listener) {
        Room r = room(code);
        Room.Player p = r == null ? null : player(r, pid, token);
        if (p == null) {
            listener.close();
            return;
        }
        if (p.listener != null) p.listener.close();
        p.listener = listener;
        ObjectNode hello = Json.object();
        hello.set("players", r.roster());
        listener.send("hello", Json.write(hello.put("open", r.open)));
        r.broadcast("join", Json.object().put("pid", pid).put("name", p.name), pid);
    }

    public synchronized void disconnected(String code, String pid, RoomListener listener) {
        Room r = room(code);
        Room.Player p = r == null ? null : r.players.get(pid);
        if (p == null || p.listener != listener) return;
        p.listener = null;
        p.silentSince = clock.millis();
        if (!pid.equals(r.hostId)) remove(r, pid);
    }

    /** Positions, block changes and chat from one player. */
    public synchronized void update(String code, JsonNode body) {
        Room r = room(code);
        Room.Player p = r == null ? null : player(r, body);
        Rejected.unless(p != null, Reason.FORBIDDEN);
        r.lastActivity = clock.millis();
        JsonNode pos = body.path("pos");
        if (pos.isArray() && pos.size() >= 5) p.position = position(pos, p.name, Json.text(body, "skin"));
        ArrayNode changed = Json.array();
        JsonNode sent = body.path("edits");
        for (int i = 0; sent.isArray() && i < Math.min(sent.size(), MAX_EDITS_PER_SEND); i++) {
            JsonNode e = sent.get(i);
            if (!e.isArray() || e.size() < 4) continue;
            int x = whole(e.get(0), -1e7, 1e7);
            int y = whole(e.get(1), -1e3, 1e4);
            int z = whole(e.get(2), -1e7, 1e7);
            int block = whole(e.get(3), 0, 60_000);
            if (r.edit(x, y, z, block)) changed.addArray().add(x).add(y).add(z).add(block);
        }
        if (!changed.isEmpty()) r.broadcast("e", changed, Json.text(body, "pid"));
        String said = chatOpen ? filter.clean(clean(Json.text(body, "chat"), 200)) : "";
        if (!said.isEmpty()) r.broadcast("c", Json.object().put("name", p.name).put("t", said), null);
    }

    public synchronized void leave(String code, JsonNode body) {
        Room r = room(code);
        if (r == null || player(r, body) == null) return;
        String pid = Json.text(body, "pid");
        if (pid.equals(r.hostId)) close(r, "The host closed the server");
        else remove(r, pid);
    }

    /** Called ten times a second: tells everyone where everyone is. */
    public synchronized void broadcastPositions() {
        for (Room r : rooms.values()) {
            ObjectNode snapshot = Json.object();
            r.players.forEach((pid, p) -> {
                if (p.position != null) snapshot.set(pid, p.position);
            });
            if (!snapshot.isEmpty()) r.broadcast("p", snapshot, null);
        }
    }

    /** Closes rooms whose pass ran out or that nobody uses, and drops players who never connected. */
    public synchronized void sweep() {
        long now = clock.millis();
        for (Room r : new ArrayList<>(rooms.values())) {
            r.players.entrySet().removeIf(e -> !e.getKey().equals(r.hostId) && e.getValue().listener == null
                    && now - e.getValue().silentSince > UNCONNECTED_MS);
            if (r.expires > 0 && now > r.expires) close(r, "The server pass ran out");
            else if (r.host().listener == null && now - r.host().silentSince > HOST_AWAY_MS) close(r, "The host left");
            else if (now - r.lastActivity > IDLE_MS) close(r, "Nobody was here for a while");
        }
    }

    private void remove(Room r, String pid) {
        r.players.remove(pid);
        r.broadcast("leave", Json.object().put("pid", pid), null);
    }

    private void close(Room r, String why) {
        r.broadcast("closed", Json.object().put("why", why), null);
        r.players.values().forEach(p -> {
            if (p.listener != null) p.listener.close();
        });
        rooms.remove(r.id);
    }

    private Room room(String code) {
        return code == null ? null : rooms.get(code.toUpperCase(Locale.ROOT));
    }

    private static Room.Player player(Room r, JsonNode body) {
        return player(r, Json.text(body, "pid"), Json.text(body, "token"));
    }

    private static Room.Player player(Room r, String pid, String token) {
        Room.Player p = pid == null ? null : r.players.get(pid);
        return p != null && Secrets.matches(p.token, token) ? p : null;
    }

    private String name(JsonNode body, String fallback, int max) {
        String name = filter.clean(clean(Json.text(body, "name"), max));
        return name.isEmpty() ? fallback : name;
    }

    private static ObjectNode worldSettings(JsonNode w) {
        String type = clean(Json.text(w, "wt"), 20);
        ObjectNode out = Json.object()
                .put("seed", (long) Math.floor(clamp(Json.number(w, "seed", 0), Integer.MIN_VALUE, Integer.MAX_VALUE)))
                .put("wt", type.isEmpty() ? "normal" : type)
                .put("size", (long) Math.floor(clamp(Json.number(w, "size", 0), 16, 1e9)))
                .put("mode", Json.text(w, "mode").equals("survival") ? "survival" : "creative");
        out.set("time", Json.num(clamp(Json.number(w, "time", 0), 0, 240)));
        return out;
    }

    private static ArrayNode position(JsonNode pos, String name, String skin) {
        double[][] limits = {{-1e7, 1e7}, {-1e3, 1e4}, {-1e7, 1e7}, {-10, 10}, {-2, 2}};
        ArrayNode out = Json.array();
        for (int i = 0; i < limits.length; i++) out.add(Json.num(bounded(pos.get(i), limits[i][0], limits[i][1])));
        return out.add(name).add(clean(skin, 12));
    }

    private static double bounded(JsonNode v, double low, double high) {
        double d = v.isNumber() || v.isTextual() ? v.asDouble(0) : 0;
        return Double.isFinite(d) ? clamp(d, low, high) : 0;
    }

    private static int whole(JsonNode v, double low, double high) {
        return (int) Math.floor(bounded(v, low, high));
    }

    private static double clamp(double v, double low, double high) {
        return Math.max(low, Math.min(high, v));
    }

    private static long clamp(long v, long fallback, long max) {
        return Math.max(1, Math.min(max, v == 0 ? fallback : v));
    }

    private static String clean(String s, int max) {
        String t = s.replaceAll("[^A-Za-z0-9_ .\\-']", "").strip();
        return t.substring(0, Math.min(max, t.length()));
    }
}
