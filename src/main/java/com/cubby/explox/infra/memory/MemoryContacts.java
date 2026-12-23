package com.cubby.explox.infra.memory;

import com.cubby.explox.repository.ContactMessage;
import com.cubby.explox.repository.ContactRepository;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

public final class MemoryContacts implements ContactRepository {
    private final LinkedList<ContactMessage> messages = new LinkedList<>();
    private long nextId = 1;

    @Override
    public synchronized void add(ContactMessage m) {
        messages.addFirst(new ContactMessage(String.format("%024x", nextId++), m.at(), m.name(), m.reply(),
                m.message(), m.photos(), m.ticket(), m.replies(), m.pub()));
    }

    @Override
    public synchronized List<ContactMessage> newest(int limit) {
        return select(m -> true, limit);
    }

    @Override
    public synchronized List<ContactMessage> newestPublic(int limit) {
        return select(ContactMessage::pub, limit);
    }

    @Override
    public synchronized List<ContactMessage> byTickets(List<String> tickets) {
        return select(m -> tickets.contains(m.ticket()), tickets.size());
    }

    @Override
    public synchronized boolean setPublic(String id, boolean pub) {
        return change(id, m -> new ContactMessage(m.id(), m.at(), m.name(), m.reply(), m.message(), m.photos(),
                m.ticket(), m.replies(), pub));
    }

    @Override
    public synchronized boolean addReply(String id, ContactMessage.Reply reply) {
        return change(id, m -> {
            List<ContactMessage.Reply> replies = new ArrayList<>(m.replies());
            replies.add(reply);
            return new ContactMessage(m.id(), m.at(), m.name(), m.reply(), m.message(), m.photos(), m.ticket(),
                    List.copyOf(replies), m.pub());
        });
    }

    @Override
    public synchronized void delete(String id) {
        messages.removeIf(m -> m.id().equalsIgnoreCase(id));
    }

    private List<ContactMessage> select(Predicate<ContactMessage> wanted, int limit) {
        return messages.stream().filter(wanted).limit(limit).toList();
    }

    private boolean change(String id, UnaryOperator<ContactMessage> edit) {
        var it = messages.listIterator();
        while (it.hasNext()) {
            ContactMessage m = it.next();
            if (m.id().equalsIgnoreCase(id)) {
                it.set(edit.apply(m));
                return true;
            }
        }
        return false;
    }
}
