package com.cubby.explox.repository;

import com.cubby.explox.domain.Wallet;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Players' money. Every method is all or nothing, however many accounts it touches. */
public interface WalletRepository {
    /**
     * A change of money, recorded for good. The same id is only ever carried out once.
     *
     * @param accounts  whose wallets the change is given, in this order
     * @param request   what was asked, kept to recognise a repeat
     * @param expiresAt when the record may be forgotten, or null for never
     */
    record Entry(String id, String kind, List<String> accounts, JsonNode request, long at, Long expiresAt) {}

    /** The new wallets, in the entry's order, and what to remember as the answer. */
    record Outcome(List<Wallet> wallets, JsonNode answer) {}

    /** @param repeated the id was used before; request and answer are the ones stored then */
    record Posted(boolean repeated, JsonNode request, JsonNode answer) {}

    /**
     * One entry of a shared-world document (see {@link WorldRepository}) that changes hands together with the money.
     * Null stands for no entry.
     *
     * @param expected exactly as it was read; anything else now, and nothing happens at all
     */
    record Swap(String doc, String key, JsonNode expected, JsonNode next) {}

    Optional<Wallet> find(String name);

    /** What came of an earlier change with this id. */
    Optional<Posted> posted(String id);

    /** Gives an existing account its wallet, unless it has one. */
    void open(String name, Wallet opening);

    /**
     * Applies the rule to the accounts' current wallets. If it throws, nothing changes. It may run more than once.
     * Every account must have a wallet.
     *
     * @param swaps carried out in the same step; a refusal with {@code CONFLICT} if one does not find what it expects
     */
    Posted post(Entry entry, List<Swap> swaps, Function<List<Wallet>, Outcome> rule);

    default Posted post(Entry entry, Function<List<Wallet>, Outcome> rule) {
        return post(entry, List.of(), rule);
    }

    /** Marks every unclaimed purchase claimed and adds it to the wallet, and returns those purchases. */
    List<JsonNode> claimGrants(String name, BiFunction<Wallet, JsonNode, Wallet> credit);
}
