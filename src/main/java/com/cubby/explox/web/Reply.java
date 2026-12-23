package com.cubby.explox.web;

import com.cubby.explox.domain.Json;
import java.util.function.Consumer;

/** What an endpoint answers: one JSON value, or a live event stream. */
public sealed interface Reply {
    /** @param version what the ETag header says, or null for none */
    record Value(int status, Object body, Long version) implements Reply {
        Value withVersion(long newVersion) {
            return new Value(status, body, newVersion);
        }
    }

    /** A finished web page for a person. It may not load or run anything; {@code styleHash} allows its one style. */
    record Page(String html, String styleHash) implements Reply {}

    record Live(Consumer<EventStream> session) implements Reply {}

    static Value ok(Object body) {
        return new Value(200, body == null ? Json.MAPPER.nullNode() : body, null);
    }

    /** {@code {"ok":true}} */
    static Value done() {
        return ok(Json.object().put("ok", true));
    }

    static Value status(int status, Object body) {
        return new Value(status, body, null);
    }
}
