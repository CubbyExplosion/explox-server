package com.cubby.explox.web;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The table of endpoints. A new endpoint is one line in its routes class. */
public final class Router {
    @FunctionalInterface
    public interface Endpoint {
        Reply handle(Call call);
    }

    private static final String CLOSED = "this version of the game is too old: please reload the page";

    private record Prefix(String path, Endpoint endpoint) {}

    private final Map<String, Endpoint> exact = new HashMap<>();
    private final List<Prefix> prefixes = new ArrayList<>();
    private final boolean oldRoutesOpen;

    /** @param oldRoutesOpen the owner's switch for routes that trust whatever name the caller gives */
    public Router(boolean oldRoutesOpen) {
        this.oldRoutesOpen = oldRoutesOpen;
    }

    public void get(String path, Endpoint endpoint) {
        add("GET", path, endpoint);
    }

    public void post(String path, Endpoint endpoint) {
        add("POST", path, endpoint);
    }

    /** Everything under a path that no exact route took, whatever the method. */
    public void under(String path, Endpoint endpoint) {
        prefixes.add(new Prefix(path, endpoint));
    }

    /** A route of the old games that does not prove who is asking. Answers 410 unless the owner switched them on. */
    public void oldGet(String path, Endpoint endpoint) {
        get(path, whileOpen(endpoint));
    }

    public void oldPost(String path, Endpoint endpoint) {
        post(path, whileOpen(endpoint));
    }

    public void oldUnder(String path, Endpoint endpoint) {
        under(path, whileOpen(endpoint));
    }

    /** A feature area that answers unknown routes with its own message, as the old modules did. */
    public void unknownUnder(String path) {
        under(path, call -> unknownRoute());
    }

    private Endpoint whileOpen(Endpoint endpoint) {
        return oldRoutesOpen ? endpoint : call -> {
            throw new Rejected(Reason.GONE, CLOSED);
        };
    }

    private void add(String method, String path, Endpoint endpoint) {
        if (exact.put(method + " " + path, endpoint) != null) throw new IllegalStateException("twice: " + path);
    }

    static Reply unknownRoute() {
        return Reply.status(404, Json.object().put("ok", false).put("error", "unknown route"));
    }

    Reply route(Call call) {
        Endpoint found = exact.get(call.method() + " " + call.path());
        if (found != null) return found.handle(call);
        for (Prefix p : prefixes) {
            if (call.path().startsWith(p.path())) {
                return p.endpoint().handle(call.withRest(call.path().substring(p.path().length())));
            }
        }
        return notFound();
    }

    static Reply.Value notFound() {
        return Reply.status(404, Json.object().put("error", "not found"));
    }
}
