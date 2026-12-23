package com.cubby.explox.infra.memory;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Wallet;
import com.cubby.explox.repository.Account;
import com.cubby.explox.repository.AccountRepository;
import com.cubby.explox.repository.EntitlementRepository;
import com.cubby.explox.repository.Grant;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Consumer;

/** Accounts and what they bought, held in memory. For tests and local runs. */
public final class MemoryAccounts implements AccountRepository, EntitlementRepository {
    static final class Stored {
        String password;
        JsonNode data;
        long saveVersion;
        Long signupAt;
        Long lastPlayedAt;
        ObjectNode entitlements;
        Wallet wallet;
    }

    private final Map<String, Stored> accounts = new LinkedHashMap<>();

    @Override
    public synchronized Optional<Account> find(String name) {
        Stored s = accounts.get(name);
        return s == null ? Optional.empty() : Optional.of(account(name, s, s.password));
    }

    @Override
    public synchronized Optional<String> findName(String name) {
        if (accounts.containsKey(name)) return Optional.of(name);
        return accounts.keySet().stream().filter(n -> n.equalsIgnoreCase(name)).findFirst();
    }

    @Override
    public synchronized Optional<Account> findWithoutSave(String name) {
        Stored s = accounts.get(name);
        return s == null ? Optional.empty()
                : Optional.of(new Account(name, s.password, null, s.saveVersion, s.signupAt, s.lastPlayedAt));
    }

    @Override
    public synchronized List<String> names() {
        return List.copyOf(accounts.keySet());
    }

    @Override
    public synchronized void forEach(Consumer<Account> reader) {
        accounts.forEach((name, s) -> reader.accept(account(name, s, null)));
    }

    @Override
    public synchronized boolean create(String name, String password, long now) {
        if (accounts.containsKey(name)) return false;
        Stored s = new Stored();
        s.password = password;
        s.data = Json.object();
        s.signupAt = now;
        s.lastPlayedAt = now;
        accounts.put(name, s);
        return true;
    }

    @Override
    public synchronized void saveData(String name, JsonNode data, long now) {
        Stored s = accounts.computeIfAbsent(name, n -> {
            Stored created = new Stored();
            created.signupAt = now;
            return created;
        });
        store(s, data, now);
    }

    @Override
    public synchronized OptionalLong saveDataIf(String name, JsonNode data, long expected, long now) {
        Stored s = accounts.get(name);
        if (s == null || s.saveVersion != expected) return OptionalLong.empty();
        store(s, data, now);
        return OptionalLong.of(s.saveVersion);
    }

    private static void store(Stored s, JsonNode data, long now) {
        s.data = data.deepCopy();
        s.saveVersion++;
        s.lastPlayedAt = now;
    }

    @Override
    public synchronized boolean replacePassword(String name, String expected, String next) {
        Stored s = accounts.get(name);
        if (s == null || !Objects.equals(expected, s.password)) return false;
        s.password = next;
        return true;
    }

    /** The parts MemoryWallets works on, while holding this object's lock. */
    Stored stored(String name) {
        return accounts.get(name);
    }

    @Override
    public synchronized Optional<JsonNode> entitlementsOf(String name) {
        Stored s = accounts.get(name);
        return s == null || s.entitlements == null ? Optional.empty() : Optional.of(s.entitlements.deepCopy());
    }

    @Override
    public synchronized boolean addGrant(String name, Grant grant, String ref, long now) {
        ObjectNode e = entitlements(name);
        ArrayNode pending = e.withArray("pendingGrants");
        for (JsonNode g : pending) if (g.path("ref").asText().equals(ref)) return false;
        pending.addObject().put("sip", grant.sip()).put("elite", grant.elite()).put("ts", now).put("claimed", false)
                .put("ref", ref);
        if (grant.discountPct() > 0) e.put("discountPct", grant.discountPct());
        if (!grant.items().isEmpty()) {
            ArrayNode unlocked = e.withArray("unlockedItems");
            for (String item : grant.items()) {
                boolean has = false;
                for (JsonNode u : unlocked) has |= u.asText().equals(item);
                if (!has) unlocked.add(item);
            }
        }
        return true;
    }

    @Override
    public synchronized void activateRental(String name, String vehicle, String subscriptionId) {
        ObjectNode rentals = entitlements(name).withObject("/rentals");
        if (rentals.path(vehicle).path("subscriptionId").asText().equals(subscriptionId)) return;
        rentals.putObject(vehicle).put("active", true).put("subscriptionId", subscriptionId);
    }

    @Override
    public synchronized void endRental(String name, String vehicle, String subscriptionId) {
        ObjectNode rentals = entitlements(name).withObject("/rentals");
        JsonNode current = rentals.get(vehicle);
        if (current == null || current.path("subscriptionId").asText().equals(subscriptionId)) {
            rentals.putObject(vehicle).put("active", false).put("subscriptionId", subscriptionId);
        }
    }

    @Override
    public synchronized List<JsonNode> claimPending(String name) {
        List<JsonNode> claimed = new ArrayList<>();
        Stored s = accounts.get(name);
        if (s == null || s.entitlements == null) return claimed;
        for (JsonNode g : s.entitlements.path("pendingGrants")) {
            if (!g.path("claimed").asBoolean()) {
                claimed.add(g.deepCopy());
                ((ObjectNode) g).put("claimed", true);
            }
        }
        return claimed;
    }

    private ObjectNode entitlements(String name) {
        Stored s = accounts.computeIfAbsent(name, n -> new Stored());
        if (s.entitlements == null) s.entitlements = Json.object();
        return s.entitlements;
    }

    private static Account account(String name, Stored s, String password) {
        return new Account(name, password, s.data == null ? null : s.data.deepCopy(), s.saveVersion, s.signupAt,
                s.lastPlayedAt);
    }
}
