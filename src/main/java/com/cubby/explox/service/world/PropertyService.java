package com.cubby.explox.service.world;

import com.cubby.explox.domain.ChatFilter;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Keys;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Who owns which land lot, and the shops players have opened. */
public final class PropertyService {
    static final String LAND = "land";
    /** Lots that were paid for here: {@code {lotId: {owner, price?}}}, with the price while they are for sale. */
    static final String DEEDS = "land_deeds";
    private static final int MAX_SHOP_CHARS = 4_000;
    private static final int MAX_SHOPS = 5_000;

    private final WorldRepository world;
    private final ChatFilter filter;

    public PropertyService(WorldRepository world, ChatFilter filter) {
        this.world = world;
        this.filter = filter;
    }

    public JsonNode land() {
        return world.read(LAND).orElseGet(Json::object);
    }

    public void setLand(JsonNode body) {
        Rejected.unless(Json.truthy(body.get("lotId")), Reason.INVALID);
        String lot = Keys.storageKey(Json.text(body, "lotId"));
        JsonNode owner = body.get("owner");
        world.compute(LAND, lot, old -> Json.truthy(owner) ? Change.put(owner, null) : Change.remove(null));
    }

    /** A signed-in player keeps their own lot, or gives it back. A new one has to be bought: {@link LandMarketService}. */
    public void keepLand(String player, JsonNode body) {
        String lot = Keys.storageKey(Json.text(body, "lotId"));
        boolean release = Json.truthy(body.get("release"));
        // First, so that a lot can never be sold while it is being given back.
        if (release) {
            world.compute(DEEDS, lot, old -> Json.text(old, "owner").equals(player) ? Change.remove(null) : Change.keep(null));
        }
        world.compute(LAND, lot, old -> {
            Rejected.unless(old == null || old.asText().equals(player), Reason.CONFLICT, "somebody else owns that lot");
            Rejected.unless(old != null || release, Reason.CONFLICT, "that lot has to be bought");
            return release ? Change.remove(null) : Change.keep(null);
        });
    }

    /** A signed-in player's own shop. */
    public void openShop(String player, JsonNode body) {
        ObjectNode shop = Json.object().put("owner", player).put("storeId", cut(Json.text(body, "storeId")))
                .put("customName", filter.clean(cut(Json.text(body, "customName"))));
        shop.set("x", Json.num(Json.number(body, "x", 0)));
        shop.set("z", Json.num(Json.number(body, "z", 0)));
        JsonNode all = shops();
        // Old account names may contain characters a storage key must not.
        String key = Keys.storageKey(player);
        Rejected.unless(all.has(key) || all.size() < MAX_SHOPS, Reason.CONFLICT, "there is no room for more shops");
        world.compute("shops", key, old -> Change.put(shop, null));
    }

    private static String cut(String s) {
        return s.substring(0, Math.min(60, s.length()));
    }

    public JsonNode shops() {
        return world.read("shops").orElseGet(Json::object);
    }

    public void setShop(JsonNode body) {
        String owner = Keys.storageKey(Json.text(body, "owner"));
        Rejected.unless(body.isObject() && Json.write(body).length() <= MAX_SHOP_CHARS, Reason.INVALID);
        ObjectNode shop = body.deepCopy();
        if (shop.path("customName").isTextual()) shop.put("customName", filter.clean(shop.get("customName").asText()));
        world.compute("shops", owner, old -> Change.put(shop, null));
    }
}
