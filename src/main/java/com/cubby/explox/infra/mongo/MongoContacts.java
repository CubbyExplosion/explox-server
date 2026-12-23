package com.cubby.explox.infra.mongo;

import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;

import com.cubby.explox.repository.ContactMessage;
import com.cubby.explox.repository.ContactRepository;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import java.util.ArrayList;
import java.util.List;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

public final class MongoContacts implements ContactRepository {
    private final MongoCollection<Document> messages;

    public MongoContacts(MongoCollection<Document> messages) {
        this.messages = messages;
    }

    @Override
    public void add(ContactMessage m) {
        messages.insertOne(new Document("at", m.at()).append("name", m.name()).append("reply", m.reply())
                .append("message", m.message()).append("photos", m.photos()).append("ticket", m.ticket())
                .append("replies", new ArrayList<>()).append("pub", m.pub()));
    }

    @Override
    public List<ContactMessage> newest(int limit) {
        return find(new Document(), limit);
    }

    @Override
    public List<ContactMessage> newestPublic(int limit) {
        return find(eq("pub", true), limit);
    }

    @Override
    public List<ContactMessage> byTickets(List<String> tickets) {
        return find(in("ticket", tickets), tickets.size());
    }

    @Override
    public boolean setPublic(String id, boolean pub) {
        return messages.updateOne(byId(id), Updates.set("pub", pub)).getMatchedCount() > 0;
    }

    @Override
    public boolean addReply(String id, ContactMessage.Reply reply) {
        Document r = new Document("at", reply.at()).append("text", reply.text());
        return messages.updateOne(byId(id), Updates.push("replies", r)).getMatchedCount() > 0;
    }

    @Override
    public void delete(String id) {
        messages.deleteOne(byId(id));
    }

    private static Bson byId(String id) {
        return eq("_id", new ObjectId(id));
    }

    private List<ContactMessage> find(Bson filter, int limit) {
        List<ContactMessage> out = new ArrayList<>();
        messages.find(filter).sort(Sorts.descending("at")).limit(limit).forEach(d -> out.add(message(d)));
        return out;
    }

    private static ContactMessage message(Document d) {
        Long at = BsonJson.asLong(d.get("at"));
        List<ContactMessage.Reply> replies = d.getList("replies", Document.class, List.of()).stream()
                .map(r -> new ContactMessage.Reply(BsonJson.asLong(r.get("at")), r.getString("text"))).toList();
        return new ContactMessage(d.get("_id").toString(), at == null ? 0 : at, d.getString("name"),
                d.getString("reply"), d.getString("message"), d.getList("photos", String.class, List.of()),
                d.getString("ticket"), replies, Boolean.TRUE.equals(d.get("pub")));
    }
}
