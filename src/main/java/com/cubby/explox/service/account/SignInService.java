package com.cubby.explox.service.account;

import com.cubby.explox.domain.ChatFilter;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Passwords;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.Account;
import com.cubby.explox.repository.AccountRepository;
import com.fasterxml.jackson.databind.JsonNode;
import java.text.Normalizer;
import java.time.Clock;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Making accounts, proving who somebody is, and changing passwords, for one game's accounts. */
public final class SignInService {
    /**
     * Every try counts, right or wrong, so a burst cannot get ahead of the count.
     *
     * @param perClient  tries from one connection
     * @param perPair    tries from one connection on one account
     * @param perAccount tries on one account from everywhere; high, so that a stranger cannot easily lock its owner out
     */
    public record Limits(RateLimiter signUps, RateLimiter perClient, RateLimiter perPair, RateLimiter perAccount) {}

    // Letters of any language, digits, and single spaces, dashes or underscores between them.
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}]+(?:[ _-][\\p{L}\\p{N}]+)*");
    private static final int MIN_NAME = 2;
    private static final int MAX_NAME = 24;

    private final AccountRepository accounts;
    private final Passwords passwords;
    private final SessionService sessions;
    private final ChatFilter filter;
    private final Limits limits;
    private final Consumer<String> onSignIn;
    private final Clock clock;

    /** @param onSignIn told the account's name before its first request can arrive */
    public SignInService(AccountRepository accounts, Passwords passwords, SessionService sessions, ChatFilter filter,
                         Limits limits, Consumer<String> onSignIn, Clock clock) {
        this.accounts = accounts;
        this.passwords = passwords;
        this.sessions = sessions;
        this.filter = filter;
        this.limits = limits;
        this.onSignIn = onSignIn;
        this.clock = clock;
    }

    public JsonNode signUp(JsonNode body, String client) {
        String name = Json.text(body, "name");
        String password = Json.text(body, "password");
        Rejected.unless(name.length() >= MIN_NAME && name.length() <= MAX_NAME && NAME.matcher(name).matches()
                && Normalizer.isNormalized(name, Normalizer.Form.NFKC) && filter.isClean(name), Reason.INVALID,
                "that name is not allowed");
        passwords.requireGood(name, password);
        Rejected.unless(limits.signUps().tryAcquire(client), Reason.TOO_MANY, "slow_down");
        // "TEST" may not pretend to be "test".
        Rejected.unless(accounts.findName(name).isEmpty()
                && accounts.create(name, passwords.protect(password), clock.millis()), Reason.CONFLICT, "taken");
        return signedIn(name);
    }

    public JsonNode signIn(JsonNode body, String client) {
        String name = Json.text(body, "name");
        String password = Json.text(body, "password");
        checkPassword(name, password, client);
        return signedIn(name);
    }

    /** Needs the old password again, and signs out every other device. */
    public JsonNode changePassword(String name, JsonNode body, String client) {
        String next = Json.text(body, "newPassword");
        passwords.requireGood(name, next);
        String stored = checkPassword(name, Json.text(body, "password"), client);
        Rejected.unless(accounts.replacePassword(name, stored, passwords.protect(next)), Reason.CONFLICT, "try again");
        sessions.endAll(name);
        return signedIn(name);
    }

    /** For the owner, when somebody forgot their password or an old account never had one. */
    public void resetPassword(String name, String next) {
        passwords.requireGood(name, next);
        Account account = accounts.findWithoutSave(name)
                .orElseThrow(() -> new Rejected(Reason.NOT_FOUND, "no such account"));
        Rejected.unless(accounts.replacePassword(name, account.password(), passwords.protect(next)), Reason.CONFLICT,
                "try again");
        sessions.endAll(name);
    }

    /** Answers what is stored now. Wrong name and wrong password look the same, in words and in time. */
    private String checkPassword(String name, String password, String client) {
        Rejected.unless(limits.perClient().tryAcquire(client) && limits.perPair().tryAcquire(client + '\n' + name)
                && limits.perAccount().tryAcquire(name), Reason.TOO_MANY, "slow_down");
        Optional<Account> found = name.isEmpty() ? Optional.empty() : accounts.findWithoutSave(name);
        String stored = found.map(Account::password).orElse(null);
        Rejected.unless(passwords.matches(stored, password), Reason.NOT_SIGNED_IN, "wrong name or password");
        if (!passwords.needsUpgrade(stored)) return stored;
        String strong = passwords.protect(password);
        // Lost only if another device upgraded it at the same moment, which is just as good.
        return accounts.replacePassword(name, stored, strong) ? strong
                : accounts.findWithoutSave(name).map(Account::password).orElse(strong);
    }

    private JsonNode signedIn(String name) {
        onSignIn.accept(name);
        SessionService.Issued issued = sessions.start(name);
        return Json.object().put("ok", true).put("name", name).put("token", issued.token())
                .put("expires", issued.expiresAt());
    }
}
