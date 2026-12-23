package com.cubby.explox.service.world;

import com.cubby.explox.domain.Catalogs;
import com.cubby.explox.domain.Currency;
import com.cubby.explox.domain.Json;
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
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Buying land, from nobody or from another player, and offering one's own. Land and S.I.P. change hands in one step.
 * Only land that was paid for here can be sold on: what a game merely says it paid for is no proof.
 */
public final class LandMarketService {
    /** Between half and ten times what the lot costs new, so that nobody gives one away or asks a fortune by mistake. */
    private static final long LEAST_DIVISOR = 2;
    private static final long MOST_FACTOR = 10;
    private static final String NOT_FOR_SALE = "that lot is not for sale";

    /** @param land the owner's name as it is stored, or null; the deed likewise */
    private record State(JsonNode land, JsonNode deed) {
        String owner() {
            return land == null ? null : land.asText();
        }

        boolean paidFor() {
            return land != null && Json.text(deed, "owner").equals(owner());
        }
    }

    private final WorldRepository world;
    private final Map<String, Catalogs.Lot> lots;
    private final WalletService wallets;
    private final SocialService social;
    private final PostOffice post;
    private final RateLimiter perPlayer;

    public LandMarketService(WorldRepository world, Map<String, Catalogs.Lot> lots, WalletService wallets,
                             SocialService social, PostOffice post, RateLimiter perPlayer) {
        this.world = world;
        this.lots = lots;
        this.wallets = wallets;
        this.social = social;
        this.post = post;
        this.perPlayer = perPlayer;
    }

    public JsonNode view(String player) {
        ObjectNode answer = Json.object().put("ok", true);
        ObjectNode all = answer.putObject("lots");
        JsonNode land = document(PropertyService.LAND);
        JsonNode deeds = document(PropertyService.DEEDS);
        lots.forEach((id, lot) -> {
            State s = new State(land.get(id), deeds.get(id));
            boolean mine = player.equals(s.owner());
            all.putObject(id).put("name", lot.name()).put("owner", s.owner())
                    .put("price", mine ? asked(s).orElse(null) : cost(player, lot, s).orElse(null))
                    .put("mine", mine).put("canSell", mine && s.paidFor())
                    .put("least", least(lot)).put("most", most(lot));
        });
        return answer;
    }

    /** @param body {id, lotId, price}, the price being the one the player saw and agreed to */
    public JsonNode buy(String player, JsonNode body) {
        String id = Json.text(body, "lotId");
        Catalogs.Lot lot = lot(id);
        long price = WalletService.whole(body, "price");
        limit(player);
        ObjectNode request = Json.object().put("lotId", id).put("price", price);
        Optional<JsonNode> before = wallets.repeatedPurchase(player, request, body);
        if (before.isPresent()) return before.get();
        try {
            return buyNow(player, id, lot, price, request, body);
        } catch (Rejected refused) {
            // The same request may have come twice at once, and the other one got the land.
            return wallets.repeatedPurchase(player, request, body).orElseThrow(() -> refused);
        }
    }

    private JsonNode buyNow(String player, String id, Catalogs.Lot lot, long price, JsonNode request, JsonNode body) {
        State s = new State(document(PropertyService.LAND).get(id), document(PropertyService.DEEDS).get(id));
        Rejected.unless(!player.equals(s.owner()), Reason.CONFLICT, "that lot is yours already");
        long cost = cost(player, lot, s).orElseThrow(() -> new Rejected(Reason.CONFLICT, NOT_FOR_SALE));
        if (cost != price) throw new Rejected(Reason.CONFLICT, "the price has changed", Map.of("price", cost));
        WalletService.Transfer paid = wallets.purchase(player, s.owner(), price, request, body, List.of(
                new Swap(PropertyService.LAND, id, s.land(), Json.of(player)),
                new Swap(PropertyService.DEEDS, id, s.deed(), Json.object().put("owner", player))));
        if (!paid.repeated() && s.owner() != null) {
            post.tellOfMoney(player, s.owner(), MailKind.LAND_SALE, Json.object().put("lotId", id)
                    .put("lotName", lot.name()).put("amount", price).put("currency", Currency.SIP.field())
                    .put("alreadyInWallet", true));
        }
        return paid.answer();
    }

    public JsonNode offer(String player, JsonNode body) {
        String id = Json.text(body, "lotId");
        Catalogs.Lot lot = lot(id);
        long price = WalletService.whole(body, "price");
        if (price < least(lot) || price > most(lot)) {
            throw new Rejected(Reason.INVALID, "that price is not possible", Map.of("least", least(lot), "most", most(lot)));
        }
        return changeDeed(player, id, Json.object().put("owner", player).put("price", price));
    }

    public JsonNode withdraw(String player, JsonNode body) {
        String id = Json.text(body, "lotId");
        lot(id);
        return changeDeed(player, id, Json.object().put("owner", player));
    }

    private JsonNode changeDeed(String player, String id, ObjectNode deed) {
        limit(player);
        JsonNode land = document(PropertyService.LAND).get(id);
        Rejected.unless(land != null && land.asText().equals(player), Reason.CONFLICT, "that lot is not yours");
        world.compute(PropertyService.DEEDS, id, old -> {
            Rejected.unless(Json.text(old, "owner").equals(player), Reason.CONFLICT, "only land bought here can be sold");
            return Change.put(deed, null);
        });
        return view(player);
    }

    /** What the lot costs this player now, or empty when they cannot have it. Being kept apart looks like not for sale. */
    private Optional<Long> cost(String player, Catalogs.Lot lot, State s) {
        if (s.owner() == null) return Optional.of(lot.price());
        return asked(s).filter(price -> !social.apart(player, s.owner()));
    }

    private static Optional<Long> asked(State s) {
        return s.paidFor() && s.deed().has("price") ? Optional.of(s.deed().get("price").asLong()) : Optional.empty();
    }

    private JsonNode document(String name) {
        return world.read(name).orElseGet(Json::object);
    }

    private Catalogs.Lot lot(String id) {
        Catalogs.Lot lot = lots.get(id);
        Rejected.unless(lot != null, Reason.NOT_FOUND, "no such lot");
        return lot;
    }

    private void limit(String player) {
        Rejected.unless(perPlayer.tryAcquire(player), Reason.TOO_MANY, "slow_down");
    }

    private static long least(Catalogs.Lot lot) {
        return lot.price() / LEAST_DIVISOR;
    }

    private static long most(Catalogs.Lot lot) {
        return lot.price() * MOST_FACTOR;
    }
}
