package com.cubby.explox.service.account;

import com.cubby.explox.domain.Currency;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.domain.Wallet;
import com.cubby.explox.repository.Account;
import com.cubby.explox.repository.AccountRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.util.Optional;

/** Saved games. Used once for Explox accounts and once for EXGUN's separate ones. */
public final class AccountService {
    private static final int MAX_NAME = 100;
    // The database refuses deeper ones, and no real save comes near.
    private static final int MAX_DEPTH = 80;

    /** @param version changes with every write; a game sends it back to be sure it overwrites nothing it has not seen */
    public record Saved(JsonNode data, long version) {}

    private final AccountRepository accounts;
    private final Clock clock;

    public AccountService(AccountRepository accounts, Clock clock) {
        this.accounts = accounts;
        this.clock = clock;
    }

    public Optional<JsonNode> load(String name) {
        return accounts.find(name).map(Account::data).filter(Json::truthy);
    }

    /** A save that is not a JSON object is refused: the old server stored null and wiped the account. */
    public void save(String name, Optional<JsonNode> data) {
        accounts.saveData(name, good(name, data), clock.millis());
    }

    /** Stores the save only if it is still the one the game knows, and answers its new version. */
    public long saveOver(String name, Optional<JsonNode> data, long known) {
        return accounts.saveDataIf(name, good(name, data), known, clock.millis()).orElseThrow(
                () -> new Rejected(Reason.CHANGED, "another device saved in the meantime"));
    }

    private static JsonNode good(String name, Optional<JsonNode> data) {
        Rejected.unless(!name.isEmpty() && name.length() <= MAX_NAME, Reason.INVALID);
        Rejected.unless(data.isPresent() && data.get().isObject() && Json.storable(data.get(), MAX_DEPTH),
                Reason.INVALID, "bad save");
        return data.get();
    }

    /** The save with its version; an account that never saved has an empty one. */
    public Saved loadVersion(String name) {
        Optional<Account> found = accounts.find(name);
        return new Saved(found.map(Account::data).filter(Json::truthy).orElseGet(Json::object),
                found.map(Account::saveVersion).orElse(0L));
    }

    /** A signed-in player's save. The money in it is only a copy of the wallet, whatever the game wrote there. */
    public Saved loadWith(String name, Wallet wallet) {
        Saved save = loadVersion(name);
        return new Saved(withMoney((ObjectNode) save.data(), wallet), save.version());
    }

    /** What to store of a save a signed-in player's game sent. */
    public Optional<JsonNode> toStore(Optional<JsonNode> data, Wallet wallet) {
        return data.filter(JsonNode::isObject).map(s -> withMoney((ObjectNode) s, wallet));
    }

    private static JsonNode withMoney(ObjectNode save, Wallet wallet) {
        return save.put("sip", wallet.purse(Currency.SIP).total())
                .put("eliteCoins", wallet.purse(Currency.ELITE).total());
    }
}
