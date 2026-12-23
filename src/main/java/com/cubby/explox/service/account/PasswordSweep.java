package com.cubby.explox.service.account;

import com.cubby.explox.domain.Passwords;
import com.cubby.explox.repository.Account;
import com.cubby.explox.repository.AccountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Puts every password still stored in an old form behind the strong hash, without waiting for its owner. EXGUN's
 * were stored exactly as typed. Cannot be undone, so the owner switches it on.
 */
public final class PasswordSweep implements Runnable {
    private static final Logger LOG = LoggerFactory.getLogger(PasswordSweep.class);

    private final AccountRepository accounts;
    private final Passwords passwords;

    public PasswordSweep(AccountRepository accounts, Passwords passwords) {
        this.accounts = accounts;
        this.passwords = passwords;
    }

    @Override
    public void run() {
        int done = 0;
        for (String name : accounts.names()) {
            String stored = accounts.findWithoutSave(name).map(Account::password).orElse(null);
            if (stored == null || stored.isEmpty() || passwords.isProtected(stored)) continue;
            if (accounts.replacePassword(name, stored, passwords.protectOld(stored))) done++;
        }
        LOG.info("protected {} old passwords", done);
    }
}
