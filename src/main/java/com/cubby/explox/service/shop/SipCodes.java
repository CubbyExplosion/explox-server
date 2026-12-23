package com.cubby.explox.service.shop;

import com.cubby.explox.domain.Codes;
import com.cubby.explox.domain.Json;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;

/** One-time codes worth S.I.P., made by the ad reward and by merch orders, redeemed once. */
public final class SipCodes {
    private static final String DOC = "exworld_sipcodes";

    private final WorldRepository world;
    private final Codes codes;
    private final Clock clock;

    public SipCodes(WorldRepository world, Codes codes, Clock clock) {
        this.world = world;
        this.codes = codes;
        this.clock = clock;
    }

    String newCode() {
        return codes.prefixed("SIP");
    }

    /** Creates the code unless it already exists. */
    void ensure(String code, long sip, String from) {
        ObjectNode entry = Json.object().put("sip", sip).put("used", false).put("made", clock.millis());
        if (from != null) entry.put("from", from);
        world.compute(DOC, code, old -> old == null ? Change.put(entry, null) : Change.keep(null));
    }

    JsonNode find(String code) {
        return world.compute(DOC, code, Change::keep);
    }

    /** True only for the one caller that uses it. */
    boolean use(String code, String account) {
        return world.compute(DOC, code, old -> {
            if (old == null || old.path("used").asBoolean()) return Change.keep(false);
            ObjectNode e = old.deepCopy();
            e.put("used", true).put("usedAt", clock.millis()).put("to", account);
            return Change.put(e, true);
        });
    }

    /** Puts a code back when the S.I.P. could not be delivered. */
    void release(String code) {
        world.compute(DOC, code, old -> {
            if (old == null) return Change.keep(null);
            ObjectNode e = old.deepCopy();
            e.put("used", false).remove("usedAt");
            e.remove("to");
            return Change.put(e, null);
        });
    }
}
