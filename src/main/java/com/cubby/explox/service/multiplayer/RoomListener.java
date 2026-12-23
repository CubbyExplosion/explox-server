package com.cubby.explox.service.multiplayer;

/** A player's live connection, as the room sees it. Implementations must never block. */
public interface RoomListener {
    void send(String event, String json);

    void close();
}
