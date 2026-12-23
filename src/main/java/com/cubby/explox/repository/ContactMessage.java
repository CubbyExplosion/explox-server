package com.cubby.explox.repository;

import java.util.List;

/** A message to the site owner. {@code id} is null until stored. */
public record ContactMessage(String id, long at, String name, String reply, String message, List<String> photos,
                             String ticket, List<Reply> replies, boolean pub) {
    public record Reply(long at, String text) {}
}
