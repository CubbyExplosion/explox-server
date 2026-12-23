package com.cubby.explox.service.shop;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Keys;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.AccountRepository;
import com.cubby.explox.repository.EntitlementRepository;
import com.cubby.explox.repository.Grant;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.util.Locale;

/** Spending the S.I.P. codes that come with merch orders. Each works once, for any Explox account. */
public final class SipRewardService {
    private final SipCodes codes;
    private final AccountRepository accounts;
    private final EntitlementRepository entitlements;
    private final RateLimiter guesses;
    private final Clock clock;

    public SipRewardService(SipCodes codes, AccountRepository accounts,
                            EntitlementRepository entitlements, RateLimiter guesses, Clock clock) {
        this.codes = codes;
        this.accounts = accounts;
        this.entitlements = entitlements;
        this.guesses = guesses;
        this.clock = clock;
    }

    /**
     * This used to give 100 S.I.P. a day for clicking an ad, which advertising rules forbid. Games that still ask
     * get a polite answer and no code.
     */
    public JsonNode noMoreCodes() {
        return Json.object().put("ok", false).put("error", "The daily S.I.P. codes have ended.");
    }

    /** The old way in, by account name: a code can only ever add money to an account. */
    public JsonNode redeem(JsonNode body, String client) {
        String code = Json.text(body, "code").strip().toUpperCase(Locale.ROOT);
        String wanted = Json.text(body, "name").strip();
        String name = wanted.substring(0, Math.min(40, wanted.length()));
        Rejected.unless(!code.isEmpty() && !name.isEmpty(), Reason.INVALID, "Type the code and the account name.");
        Rejected.unless(guesses.tryAcquire(client), Reason.TOO_MANY, "Too many tries. Wait a minute.");
        Rejected.unless(code.length() <= 40, Reason.INVALID, "That code is not valid.");
        JsonNode entry = codes.find(Keys.storageKey(code));
        Rejected.unless(entry != null, Reason.INVALID, "That code is not valid.");
        Rejected.unless(!entry.path("used").asBoolean(), Reason.INVALID, "That code was already used.");
        String account = accounts.findName(name).orElseThrow(() -> new Rejected(Reason.INVALID,
                "No Explox account has that name. Check the spelling (capital letters count)."));
        Rejected.unless(codes.use(code, account), Reason.INVALID, "That code was already used.");
        long sip = entry.path("sip").asLong();
        try {
            entitlements.addGrant(account, Grant.sip(sip), code, clock.millis());
        } catch (RuntimeException e) {
            codes.release(code);
            throw e;
        }
        return Json.object().put("ok", true).put("sip", sip).put("name", account);
    }
}
