package com.cubby.explox.service.access;

import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.domain.Secrets;
import com.fasterxml.jackson.databind.JsonNode;

/** Checks one of the owner's secrets, and stops anybody who keeps guessing. An unset secret lets nobody in. */
public final class SecretGate {
    /** What a refused caller is told. */
    public record Messages(String wrong, String tooMany) {}

    private final String secret;
    private final RateLimiter wrongTries;
    private final Messages messages;

    public SecretGate(String secret, RateLimiter wrongTries, Messages messages) {
        this.secret = secret;
        this.wrongTries = wrongTries;
        this.messages = messages;
    }

    public boolean isSet() {
        return !secret.isEmpty();
    }

    /** @param given the field of the request that holds the secret */
    public void require(JsonNode given, String client) {
        // Counted before checking, so that a burst of guesses at the same moment cannot slip past.
        Rejected.unless(wrongTries.tryAcquire(client), Reason.TOO_MANY, messages.tooMany());
        Rejected.unless(given.isTextual() && Secrets.matches(secret, given.asText()), Reason.FORBIDDEN,
                messages.wrong());
        wrongTries.giveBack(client);
    }
}
