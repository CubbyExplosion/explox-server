package com.cubby.explox.infra.memory;

import com.cubby.explox.domain.Wallet;
import com.cubby.explox.repository.WalletRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Wallets kept beside the accounts, under the accounts' lock. */
public final class MemoryWallets implements WalletRepository {
    private final MemoryAccounts accounts;
    private final MemoryWorld world;
    private final Map<String, Posted> ledger = new HashMap<>();

    public MemoryWallets(MemoryAccounts accounts, MemoryWorld world) {
        this.accounts = accounts;
        this.world = world;
    }

    @Override
    public Optional<Wallet> find(String name) {
        synchronized (accounts) {
            return Optional.ofNullable(accounts.stored(name)).map(s -> s.wallet);
        }
    }

    @Override
    public void open(String name, Wallet opening) {
        synchronized (accounts) {
            MemoryAccounts.Stored s = accounts.stored(name);
            if (s != null && s.wallet == null) s.wallet = opening;
        }
    }

    @Override
    public Optional<Posted> posted(String id) {
        synchronized (accounts) {
            return Optional.ofNullable(ledger.get(id));
        }
    }

    @Override
    public Posted post(Entry entry, List<Swap> swaps, Function<List<Wallet>, Outcome> rule) {
        synchronized (accounts) {
            Posted before = ledger.get(entry.id());
            if (before != null) return before;
            Outcome outcome = rule.apply(entry.accounts().stream().map(this::wallet).toList());
            world.swap(swaps);
            for (int i = 0; i < entry.accounts().size(); i++) {
                accounts.stored(entry.accounts().get(i)).wallet = outcome.wallets().get(i);
            }
            ledger.put(entry.id(), new Posted(true, entry.request(), outcome.answer()));
            return new Posted(false, entry.request(), outcome.answer());
        }
    }

    @Override
    public List<JsonNode> claimGrants(String name, BiFunction<Wallet, JsonNode, Wallet> credit) {
        synchronized (accounts) {
            Wallet wallet = wallet(name);
            List<ObjectNode> pending = new ArrayList<>();
            JsonNode entitlements = accounts.stored(name).entitlements;
            if (entitlements != null) {
                for (JsonNode g : entitlements.path("pendingGrants")) {
                    if (!g.path("claimed").asBoolean()) pending.add((ObjectNode) g);
                }
            }
            for (ObjectNode g : pending) wallet = credit.apply(wallet, g);
            List<JsonNode> claimed = pending.stream().map(ObjectNode::deepCopy).map(JsonNode.class::cast).toList();
            pending.forEach(g -> g.put("claimed", true));
            accounts.stored(name).wallet = wallet;
            return claimed;
        }
    }

    private Wallet wallet(String name) {
        return find(name).orElseThrow(() -> new IllegalStateException("no wallet"));
    }
}
