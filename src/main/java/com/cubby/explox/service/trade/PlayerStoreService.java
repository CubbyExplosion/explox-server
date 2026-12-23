package com.cubby.explox.service.trade;

import com.cubby.explox.domain.Catalogs;
import com.cubby.explox.domain.Currency;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Keys;
import com.cubby.explox.domain.MailKind;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WalletRepository.Swap;
import com.cubby.explox.repository.WorldRepository;
import com.cubby.explox.service.live.PostOffice;
import com.cubby.explox.service.social.SocialService;
import com.cubby.explox.service.wallet.WalletService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Stores that players run for each other. The owner pays the server for boxes of goods, sets a price, and gets what
 * others pay, also while away. What is on a shelf is the server's, so nothing is sold that was not paid for. A store is
 * known by its owner and its kind: nobody can write words on it.
 */
public final class PlayerStoreService {
    /** The stores one may walk into now: {@code {key of the owner: {owner, kind}}}. */
    private static final String OPEN = "player_stores";
    /** Each store is a document of its own with this one entry: {@code {kind, open, shelves:[{item, left, price}]}}. */
    private static final String STORE = "store";
    private static final String SHELVES = "shelves";
    private static final int MOST_LISTED = 200;
    /** When customers come at the same moment, each looks at the shelf again this often. */
    private static final int TRIES = 8;

    private final WorldRepository world;
    private final Catalogs.StoreRules rules;
    private final Map<String, Catalogs.Good> goods;
    private final WalletService wallets;
    private final SocialService social;
    private final PostOffice post;
    private final RateLimiter perPlayer;

    public PlayerStoreService(WorldRepository world, Catalogs.StoreRules rules, WalletService wallets,
                              SocialService social, PostOffice post, RateLimiter perPlayer) {
        this.world = world;
        this.rules = rules;
        this.goods = rules.goods();
        this.wallets = wallets;
        this.social = social;
        this.post = post;
        this.perPlayer = perPlayer;
    }

    /** Everything a shelf can hold and what one costs an owner. */
    public JsonNode goods() {
        ObjectNode answer = Json.object().put("ok", true).put("box", rules.box());
        ObjectNode all = answer.putObject("goods");
        goods.forEach((id, good) -> all.putObject(id).put("name", good.name()).put("price", good.price()));
        return answer;
    }

    /** The open stores of others, without those of players kept apart. */
    public JsonNode list(String player) {
        ObjectNode answer = Json.object().put("ok", true);
        ArrayNode found = answer.putArray("stores");
        for (JsonNode one : world.read(OPEN).orElseGet(Json::object)) {
            String owner = Json.text(one, "owner");
            if (found.size() >= MOST_LISTED) break;
            if (owner.equals(player) || social.apart(player, owner)) continue;
            found.addObject().put("owner", owner).put("name", kindName(one));
        }
        return answer;
    }

    public JsonNode visit(String guest, String owner) {
        JsonNode store = openStore(guest, owner);
        ObjectNode answer = Json.object().put("ok", true).put("owner", owner).put("name", kindName(store));
        ArrayNode shelves = answer.putArray(SHELVES);
        store.path(SHELVES).forEach(s -> shelves.add(shown(s)));
        return answer;
    }

    public JsonNode mine(String owner) {
        JsonNode store = read(owner).orElseGet(this::fresh);
        ObjectNode answer = Json.object().put("ok", true).put("open", store.path("open").asBoolean())
                .put("kind", Json.text(store, "kind")).put("most", rules.shelves());
        ArrayNode shelves = answer.putArray(SHELVES);
        store.path(SHELVES).forEach(s -> {
            long cost = goods.get(Json.text(s, "item")).price();
            shelves.add(shown(s).put("least", cost).put("mostPrice", cost * rules.most())
                    .put("box", cost * rules.box()));
        });
        return answer;
    }

    /** @param body {kind, open} */
    public JsonNode setOpen(String owner, JsonNode body) {
        String kind = Json.text(body, "kind");
        Rejected.unless(rules.kinds().containsKey(kind) && body.path("open").isBoolean(), Reason.INVALID,
                "unknown kind of store");
        return change(owner, store -> store.put("kind", kind).put("open", body.get("open").asBoolean()));
    }

    /** @param body {item, price}, the price of one */
    public JsonNode setPrice(String owner, JsonNode body) {
        String item = Json.text(body, "item");
        long cost = good(item).price();
        long price = WalletService.whole(body, "price");
        if (price < cost || price > cost * rules.most()) {
            throw new Rejected(Reason.INVALID, "that price is not possible",
                    Map.of("least", cost, "most", cost * rules.most()));
        }
        return change(owner, store -> requireShelf(store, item).put("price", price));
    }

    /** @param body {item}, a shelf that is empty */
    public JsonNode clear(String owner, JsonNode body) {
        String item = Json.text(body, "item");
        return change(owner, store -> {
            Rejected.unless(requireShelf(store, item).path("left").asInt() == 0, Reason.CONFLICT,
                    "that shelf is not empty");
            ArrayNode kept = Json.array();
            store.path(SHELVES).forEach(s -> {
                if (!Json.text(s, "item").equals(item)) kept.add(s);
            });
            store.set(SHELVES, kept);
        });
    }

    /** Buys a box for the owner's shelf. @param body {id, item, price}, the price of the box as the owner saw it */
    public JsonNode stock(String owner, JsonNode body) {
        String item = Json.text(body, "item");
        Catalogs.Good good = good(item);
        long cost = good.price() * rules.box();
        requirePrice(WalletService.whole(body, "price"), cost);
        ObjectNode request = Json.object().put("stock", item).put("price", cost);
        return once(owner, owner, request, body, () -> {
            Optional<JsonNode> before = read(owner);
            ObjectNode store = before.orElseGet(this::fresh).deepCopy();
            ObjectNode shelf = shelf(store, item);
            if (shelf == null) {
                Rejected.unless(store.path(SHELVES).size() < rules.shelves(), Reason.CONFLICT, "all your shelves are in use");
                shelf = store.withArray(SHELVES).addObject().put("item", item).put("left", 0)
                        .put("price", good.price() * rules.usual());
            }
            int left = shelf.path("left").asInt() + rules.box();
            Rejected.unless(left <= rules.shelfMost(), Reason.CONFLICT, "that shelf is full");
            shelf.put("left", left);
            return wallets.purchase(owner, null, cost, request, body, List.of(swap(owner, before, store)));
        });
    }

    /** @param body {id, owner, item, count, price}, the price of one as the customer saw it */
    public JsonNode buy(String buyer, JsonNode body) {
        String owner = Json.text(body, "owner");
        String item = Json.text(body, "item");
        Catalogs.Good good = good(item);
        long count = WalletService.whole(body, "count");
        long price = WalletService.whole(body, "price");
        Rejected.unless(count >= 1 && count <= rules.atOnce(), Reason.INVALID, "bad amount");
        Rejected.unless(!buyer.equals(owner), Reason.INVALID, "that is your own store");
        ObjectNode request = Json.object().put("store", owner).put("item", item).put("count", count).put("price", price);
        return once(buyer, owner, request, body, () -> {
            JsonNode before = openStore(buyer, owner);
            ObjectNode store = before.deepCopy();
            ObjectNode shelf = requireShelf(store, item);
            requirePrice(price, shelf.path("price").asLong());
            long left = shelf.path("left").asLong() - count;
            if (left < 0) {
                throw new Rejected(Reason.CONFLICT, "there are not that many left", Map.of("left", left + count));
            }
            shelf.put("left", left);
            WalletService.Transfer paid = wallets.purchase(buyer, owner, price * count, request, body,
                    List.of(swap(owner, Optional.of(before), store)));
            if (!paid.repeated()) {
                post.tellOfMoney(buyer, owner, MailKind.STORE_SALE, Json.object().put("itemId", item)
                        .put("itemName", good.name()).put("count", count).put("amount", price * count)
                        .put("currency", Currency.SIP.field()).put("alreadyInWallet", true));
            }
            return paid;
        });
    }

    /**
     * Carries out a trade once per id. If the store changed between looking and paying, because of another customer or
     * its owner, it looks again.
     */
    private JsonNode once(String player, String owner, JsonNode request, JsonNode body,
                          Supplier<WalletService.Transfer> trade) {
        Optional<JsonNode> done = wallets.repeatedPurchase(player, request, body);
        if (done.isPresent()) return done.get();
        // After the question above: somebody who lost the answer must always get to hear what became of it.
        limit(player);
        for (int i = 1; ; i++) {
            Optional<JsonNode> seen = read(owner);
            try {
                WalletService.Transfer paid = trade.get();
                refreshList(owner);
                return paid.answer();
            } catch (Rejected refused) {
                if (i >= TRIES || read(owner).equals(seen)) {
                    // The same request may have come twice at once, and the other one was carried out.
                    return wallets.repeatedPurchase(player, request, body).orElseThrow(() -> refused);
                }
            }
        }
    }

    private JsonNode change(String owner, Consumer<ObjectNode> edit) {
        limit(owner);
        world.compute(doc(owner), STORE, old -> {
            ObjectNode store = old == null ? fresh() : old.deepCopy();
            edit.accept(store);
            return Change.put(store, null);
        });
        refreshList(owner);
        return mine(owner);
    }

    /** Puts the store on the list of open ones or takes it off, as it is now. */
    private void refreshList(String owner) {
        world.compute(OPEN, Keys.ofName(owner), old -> {
            JsonNode store = read(owner).orElseGet(this::fresh);
            boolean something = false;
            for (JsonNode s : store.path(SHELVES)) something |= s.path("left").asInt() > 0;
            return store.path("open").asBoolean() && something
                    ? Change.put(Json.object().put("owner", owner).put("kind", Json.text(store, "kind")), null)
                    : Change.remove(null);
        });
    }

    private JsonNode openStore(String guest, String owner) {
        social.requireReachable(guest, owner);
        return read(owner).filter(s -> s.path("open").asBoolean())
                .orElseThrow(() -> new Rejected(Reason.NOT_FOUND, "that store is closed"));
    }

    private Optional<JsonNode> read(String owner) {
        return world.read(doc(owner)).map(d -> d.get(STORE));
    }

    private ObjectNode fresh() {
        ObjectNode store = Json.object().put("kind", rules.kinds().keySet().iterator().next()).put("open", false);
        store.putArray(SHELVES);
        return store;
    }

    private ObjectNode shown(JsonNode shelf) {
        String item = Json.text(shelf, "item");
        return Json.object().put("item", item).put("name", goods.get(item).name())
                .put("left", shelf.path("left").asInt()).put("price", shelf.path("price").asLong());
    }

    private String kindName(JsonNode store) {
        return rules.kinds().getOrDefault(Json.text(store, "kind"), "Store");
    }

    private Catalogs.Good good(String item) {
        Catalogs.Good good = goods.get(item);
        Rejected.unless(good != null, Reason.NOT_FOUND, "no such thing");
        return good;
    }

    private static ObjectNode shelf(JsonNode store, String item) {
        for (JsonNode s : store.path(SHELVES)) if (Json.text(s, "item").equals(item)) return (ObjectNode) s;
        return null;
    }

    private static ObjectNode requireShelf(JsonNode store, String item) {
        ObjectNode shelf = shelf(store, item);
        Rejected.unless(shelf != null, Reason.CONFLICT, "that is not in the store any more");
        return shelf;
    }

    private static void requirePrice(long seen, long now) {
        if (seen != now) throw new Rejected(Reason.CONFLICT, "the price has changed", Map.of("price", now));
    }

    private void limit(String player) {
        Rejected.unless(perPlayer.tryAcquire(player), Reason.TOO_MANY, "slow_down");
    }

    private static Swap swap(String owner, Optional<JsonNode> before, JsonNode after) {
        return new Swap(doc(owner), STORE, before.orElse(null), after);
    }

    private static String doc(String owner) {
        return "store:" + owner;
    }
}
