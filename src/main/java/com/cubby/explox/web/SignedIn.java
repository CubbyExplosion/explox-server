package com.cubby.explox.web;

import com.cubby.explox.service.account.SessionService;
import java.util.function.BiFunction;

/** Endpoints for one game's signed-in players. Who is asking comes from the token alone, and is checked first. */
final class SignedIn {
    private final Router router;
    private final String base;
    private final SessionService sessions;

    SignedIn(Router router, String base, SessionService sessions) {
        this.router = router;
        this.base = base;
        this.sessions = sessions;
    }

    /** @param endpoint is given the request and the name of the account it comes from */
    void get(String path, BiFunction<Call, String, Reply> endpoint) {
        router.get(base + path, proven(endpoint));
    }

    void post(String path, BiFunction<Call, String, Reply> endpoint) {
        router.post(base + path, proven(endpoint));
    }

    void under(String path, BiFunction<Call, String, Reply> endpoint) {
        router.under(base + path, proven(endpoint));
    }

    private Router.Endpoint proven(BiFunction<Call, String, Reply> endpoint) {
        return call -> endpoint.apply(call, sessions.require(call.token()));
    }
}
