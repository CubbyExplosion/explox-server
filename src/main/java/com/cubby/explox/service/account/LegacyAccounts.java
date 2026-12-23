package com.cubby.explox.service.account;

import com.cubby.explox.domain.ChatFilter;
import com.cubby.explox.domain.Passwords;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.Account;
import com.cubby.explox.repository.AccountRepository;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.util.Optional;

/**
 * The old browser games' sign-up and login, which prove nothing afterwards. Only used while the old routes are
 * switched on. An account that has signed in the new way can no longer be reached through them.
 */
public final class LegacyAccounts {
    private static final int MAX_NEW_NAME = 40;

    private final AccountRepository accounts;
    private final Passwords passwords;
    private final ChatFilter filter;
    private final RateLimiter failedLogins;
    private final Clock clock;

    public LegacyAccounts(AccountRepository accounts, Passwords passwords, ChatFilter filter,
                          RateLimiter failedLogins, Clock clock) {
        this.accounts = accounts;
        this.passwords = passwords;
        this.filter = filter;
        this.failedLogins = failedLogins;
        this.clock = clock;
    }

    /** Refuses to act for an account that is protected by a real sign-in now. */
    public void requireUnprotected(String name) {
        if (name == null || name.isEmpty()) return;
        boolean isProtected = accounts.findWithoutSave(name).map(Account::password).filter(passwords::isProtected)
                .isPresent();
        Rejected.unless(!isProtected, Reason.FORBIDDEN, "this account needs the new version of the game");
    }

    public void signUp(JsonNode body) {
        String name = string(body, "name");
        String password = string(body, "pw");
        Rejected.unless(!name.isEmpty() && passwords.acceptableFromOldGame(password), Reason.INVALID,
                "missing name/pw");
        // Names are public (account list, leaderboard), so new ones pass the chat filter.
        Rejected.unless(name.length() <= MAX_NEW_NAME && !name.isBlank() && filter.isClean(name)
                && name.chars().noneMatch(Character::isISOControl), Reason.INVALID, "that name is not allowed");
        Rejected.unless(accounts.create(name, password, clock.millis()), Reason.CONFLICT, "taken");
    }

    public boolean logIn(JsonNode body, String client) {
        Rejected.unless(failedLogins.tryAcquire(client), Reason.TOO_MANY, "slow_down");
        String name = string(body, "name");
        Optional<Account> found = name.isEmpty() ? Optional.empty() : accounts.findWithoutSave(name);
        boolean ok = found.isPresent() && passwords.matchesOldGame(found.get().password(), string(body, "pw"));
        if (ok) failedLogins.giveBack(client);
        return ok;
    }

    private static String string(JsonNode body, String field) {
        JsonNode n = body == null ? null : body.get(field);
        return n != null && n.isTextual() ? n.textValue() : "";
    }
}
