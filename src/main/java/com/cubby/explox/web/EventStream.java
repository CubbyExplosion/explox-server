package com.cubby.explox.web;

import com.cubby.explox.service.multiplayer.RoomListener;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Server-sent events to one player. Senders only queue; this request's own thread does the writing, so a slow
 * player never holds up a room.
 */
public final class EventStream implements RoomListener {
    private static final Duration KEEP_ALIVE = Duration.ofSeconds(5);
    private static final int BACKLOG = 500;
    private static final String END = "";

    private final BlockingQueue<String> queue = new LinkedBlockingQueue<>(BACKLOG);
    private final OutputStream out;
    private volatile boolean closed;

    EventStream(OutputStream out) {
        this.out = out;
    }

    @Override
    public void send(String event, String json) {
        // A player this far behind is gone; their game reconnects.
        if (!closed && !queue.offer("event: " + event + "\ndata: " + json + "\n\n")) close();
    }

    @Override
    public void close() {
        closed = true;
        queue.offer(END);
    }

    /** Writes until closed or the player goes away. */
    public void pump() {
        try {
            while (true) {
                String next = queue.poll(KEEP_ALIVE.toMillis(), TimeUnit.MILLISECONDS);
                if (next == null) next = closed ? END : ": ka\n\n";
                if (next.equals(END)) return;
                out.write(next.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (IOException e) {
            closed = true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
