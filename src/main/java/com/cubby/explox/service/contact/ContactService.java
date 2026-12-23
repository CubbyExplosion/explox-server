package com.cubby.explox.service.contact;

import com.cubby.explox.domain.ChatFilter;
import com.cubby.explox.domain.Codes;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.ContactMessage;
import com.cubby.explox.repository.ContactRepository;
import com.cubby.explox.service.access.SecretGate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The website's message box: visitors send, only the owner reads, and what the owner approves shows on
 * a public wall. No filter knows every name, school or town, so nothing is published by itself.
 */
public final class ContactService {
    private static final Pattern PHOTO = Pattern.compile("data:image/(jpeg|png|webp|gif);base64,[A-Za-z0-9+/=]+");
    private static final Pattern TICKET = Pattern.compile("[a-f0-9]{24}");
    private static final int MAX_PHOTOS = 3;
    private static final int MAX_PHOTO_CHARS = 1_500_000;
    private static final long WALL_CACHE_MS = 15_000;
    private static final String EVERYBODY = "everybody";
    private static final String TOO_MANY = "Too many messages \u2014 try again later.";

    /** @param all        messages from everybody together
     *  @param withPhotos those of them that bring photos */
    public record Limits(RateLimiter perClient, RateLimiter all, RateLimiter withPhotos) {}

    private final ContactRepository messages;
    private final ChatFilter filter;
    private final Codes codes;
    private final Limits limits;
    private final SecretGate owner;
    private final Clock clock;
    private JsonNode wall;
    private long wallAt;

    public ContactService(ContactRepository messages, ChatFilter filter, Codes codes, Limits limits,
                          SecretGate owner, Clock clock) {
        this.messages = messages;
        this.filter = filter;
        this.codes = codes;
        this.limits = limits;
        this.owner = owner;
        this.clock = clock;
    }

    public JsonNode send(Supplier<Optional<JsonNode>> body, String client) {
        Rejected.unless(limits.perClient().tryAcquire(client), Reason.TOO_MANY, TOO_MANY);
        JsonNode b = body.get().orElseThrow(() -> new Rejected(Reason.INVALID, "Bad or too-large message."));
        String message = cut(Json.text(b, "message").strip(), 2000);
        Rejected.unless(!message.isEmpty(), Reason.INVALID, "Write a message first.");
        List<String> photos = photos(b.path("photos"));
        // Photos are large and the database is small: strangers together must not be able to fill it.
        Rejected.unless(limits.all().tryAcquire(EVERYBODY), Reason.TOO_MANY, TOO_MANY);
        Rejected.unless(photos.isEmpty() || limits.withPhotos().tryAcquire(EVERYBODY), Reason.TOO_MANY,
                "Too many photos today \u2014 send it without one, or try again tomorrow.");
        String name = Json.text(b, "name").strip();
        // An unguessable code the sender keeps, to read the owner's replies to this message only.
        String ticket = codes.hex(12);
        messages.add(new ContactMessage(null, clock.millis(), cut(name, 60), cut(Json.text(b, "reply").strip(), 120),
                message, photos, ticket, List.of(), false));
        return Json.object().put("ok", true).put("ticket", ticket);
    }

    /** Name, message and owner replies only: never photos or the contact field. */
    public synchronized JsonNode wall() {
        if (wall == null || clock.millis() - wallAt > WALL_CACHE_MS) {
            ObjectNode out = Json.object().put("ok", true);
            ArrayNode list = out.putArray("messages");
            for (ContactMessage m : messages.newestPublic(60)) {
                String name = filter.clean(cut(m.name(), 24));
                ObjectNode row = list.addObject().put("at", m.at()).put("name", name.isEmpty() ? "Anonymous" : name)
                        .put("message", cut(filter.clean(m.message()), 2000));
                ArrayNode replies = row.putArray("replies");
                m.replies().forEach(r -> replies.addObject().put("at", r.at())
                        .put("text", cut(filter.clean(r.text()), 2000)));
            }
            wall = out;
            wallAt = clock.millis();
        }
        return wall;
    }

    public JsonNode repliesFor(JsonNode body) {
        List<String> tickets = new ArrayList<>();
        for (JsonNode t : body.path("tickets")) {
            if (tickets.size() < 10 && t.isTextual() && TICKET.matcher(t.asText()).matches()) tickets.add(t.asText());
        }
        ObjectNode out = Json.object().put("ok", true);
        ArrayNode threads = out.putArray("threads");
        if (tickets.isEmpty()) return out;
        for (ContactMessage m : messages.byTickets(tickets)) {
            threads.addObject().put("ticket", m.ticket()).put("at", m.at()).put("message", cut(m.message(), 300))
                    .set("replies", Json.of(m.replies()));
        }
        return out;
    }

    public JsonNode inbox(JsonNode body, String client) {
        Rejected.unless(owner.isSet(), Reason.UNAVAILABLE,
                "The owner key is not set on the server yet.");
        owner.require(body.path("key"), client);
        ObjectNode out = Json.object().put("ok", true);
        ArrayNode list = out.putArray("messages");
        for (ContactMessage m : messages.newest(200)) {
            ObjectNode row = list.addObject().put("id", m.id()).put("at", m.at()).put("name", m.name())
                    .put("reply", m.reply()).put("message", m.message());
            row.set("photos", Json.of(m.photos()));
            row.set("replies", Json.of(m.replies()));
            row.put("pub", m.pub());
        }
        return out;
    }

    public JsonNode setVisibility(JsonNode body, String client) {
        owner.require(body.path("key"), client);
        boolean pub = Json.truthy(body.get("pub"));
        boolean found = messages.setPublic(id(body), pub);
        forgetWall();
        return Json.object().put("ok", found).put("pub", pub);
    }

    public JsonNode reply(JsonNode body, String client) {
        owner.require(body.path("key"), client);
        String text = cut(Json.text(body, "text").strip(), 2000);
        Rejected.unless(!text.isEmpty(), Reason.INVALID, "Write a reply first.");
        boolean found = messages.addReply(id(body), new ContactMessage.Reply(clock.millis(), text));
        forgetWall();
        return Json.object().put("ok", found);
    }

    public void delete(JsonNode body, String client) {
        owner.require(body.path("key"), client);
        messages.delete(id(body));
        forgetWall();
    }

    private synchronized void forgetWall() {
        wall = null;
    }

    private static String id(JsonNode body) {
        String id = Json.text(body, "id");
        Rejected.unless(id.matches("[0-9a-fA-F]{24}"), Reason.INVALID);
        return id;
    }

    private static List<String> photos(JsonNode sent) {
        List<String> photos = new ArrayList<>();
        for (int i = 0; i < Math.min(MAX_PHOTOS, sent.isArray() ? sent.size() : 0); i++) {
            JsonNode p = sent.get(i);
            Rejected.unless(p.isTextual() && p.asText().length() <= MAX_PHOTO_CHARS
                    && PHOTO.matcher(p.asText()).matches(), Reason.INVALID, "A photo was not valid or was too big.");
            photos.add(p.asText());
        }
        return photos;
    }

    private static String cut(String s, int max) {
        String v = s == null ? "" : s;
        return v.substring(0, Math.min(max, v.length()));
    }
}
