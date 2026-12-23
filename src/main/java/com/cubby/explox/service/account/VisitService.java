package com.cubby.explox.service.account;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.PublicText;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.service.social.SocialService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;

/**
 * What a player may see of somebody else's save: only what is needed to visit their land and shop. The rest (notes,
 * birthday, reminders, money) stays private; the old server handed all of it to anybody.
 */
public final class VisitService {
    private static final List<String> SHOWN = List.of("plotBuildings", "landColor", "landForSale", "landInvites",
            "ownedStore", "ownedFurniture", "ownedStaff", "storeStock", "storeStockOrder", "storePrices",
            "storeListings");

    private final AccountService saves;
    private final SocialService social;
    private final PublicText publicText;

    public VisitService(AccountService saves, SocialService social, PublicText publicText) {
        this.saves = saves;
        this.social = social;
        this.publicText = publicText;
    }

    public JsonNode visit(String guest, String owner) {
        social.requireReachable(guest, owner);
        JsonNode save = saves.load(owner)
                .orElseThrow(() -> new Rejected(Reason.NOT_FOUND, "cannot reach that player"));
        ObjectNode shown = Json.object();
        for (String f : SHOWN) if (save.has(f)) shown.set(f, publicText.clean(save.get(f)));
        return shown;
    }
}
