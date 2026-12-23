package com.cubby.explox.repository;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Optional;

/** What a player paid for. Only the server writes it. */
public interface EntitlementRepository {
    Optional<JsonNode> entitlementsOf(String name);

    /** Adds a purchase. A second call with the same {@code ref} changes nothing and returns false. */
    boolean addGrant(String name, Grant grant, String ref, long now);

    /** Marks a rental live, unless this same subscription was already recorded (so a replay cannot revive it). */
    void activateRental(String name, String vehicle, String subscriptionId);

    /** Ends a rental, but only the one that belongs to this subscription. */
    void endRental(String name, String vehicle, String subscriptionId);

    /** Marks every unclaimed grant claimed, as one step, and returns them as they were. */
    List<JsonNode> claimPending(String name);
}
