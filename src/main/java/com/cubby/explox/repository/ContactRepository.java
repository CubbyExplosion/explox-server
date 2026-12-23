package com.cubby.explox.repository;

import java.util.List;

/** Lists are newest first. Ids are 24 hex characters. */
public interface ContactRepository {
    void add(ContactMessage message);

    List<ContactMessage> newest(int limit);

    List<ContactMessage> newestPublic(int limit);

    List<ContactMessage> byTickets(List<String> tickets);

    boolean setPublic(String id, boolean pub);

    boolean addReply(String id, ContactMessage.Reply reply);

    void delete(String id);
}
