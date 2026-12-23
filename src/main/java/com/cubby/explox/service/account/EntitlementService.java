package com.cubby.explox.service.account;

import com.cubby.explox.domain.Json;
import com.cubby.explox.repository.EntitlementRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

public final class EntitlementService {
    private final EntitlementRepository entitlements;

    public EntitlementService(EntitlementRepository entitlements) {
        this.entitlements = entitlements;
    }

    public JsonNode of(String name) {
        return entitlements.entitlementsOf(name).map(found -> {
            JsonNode copy = found.deepCopy();
            copy.path("pendingGrants").forEach(EntitlementService::hideReference);
            return copy;
        }).orElseGet(() -> {
            ObjectNode none = Json.object();
            none.putArray("pendingGrants");
            none.putArray("unlockedItems");
            none.put("discountPct", 0).putObject("rentals");
            return none;
        });
    }

    /** The old game's claim: it adds the purchases to the save itself. */
    public JsonNode claim(String name) {
        ObjectNode answer = Json.object();
        var claimed = answer.putArray("claimed");
        for (JsonNode grant : entitlements.claimPending(name)) {
            claimed.add(withoutReference(grant));
        }
        return answer;
    }

    public static JsonNode withoutReference(JsonNode grant) {
        JsonNode copy = grant.deepCopy();
        hideReference(copy);
        return copy;
    }

    // The payment or code a grant came from is the server's business.
    private static void hideReference(JsonNode grant) {
        if (grant instanceof ObjectNode g) g.remove("ref");
    }
}
