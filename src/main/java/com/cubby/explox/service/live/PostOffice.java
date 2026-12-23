package com.cubby.explox.service.live;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.MailKind;
import com.cubby.explox.domain.PublicText;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.service.duel.DuelService;
import com.cubby.explox.service.social.SocialService;
import com.cubby.explox.service.wallet.WalletService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Mail between signed-in players. The sender is always who is signed in, and money only travels with the wallet's help. */
public final class PostOffice {
    private static final Logger LOG = LoggerFactory.getLogger(PostOffice.class);

    /**
     * @param owners   the exact names of accounts that may send the owner's kinds of mail
     * @param chatOpen the owner's switch for all chat
     */
    public record Rules(Set<String> owners, boolean chatOpen, RateLimiter perSender) {}

    private final MailboxService boxes;
    private final SocialService social;
    private final DuelService duels;
    private final WalletService wallets;
    private final PublicText publicText;
    private final Rules rules;

    public PostOffice(MailboxService boxes, SocialService social, DuelService duels, WalletService wallets,
                      PublicText publicText, Rules rules) {
        this.boxes = boxes;
        this.social = social;
        this.duels = duels;
        this.wallets = wallets;
        this.publicText = publicText;
        this.rules = rules;
    }

    public void send(String from, JsonNode body) {
        String kind = Json.text(body, "type");
        String to = Json.text(body, "to");
        boolean owner = rules.owners().contains(from);
        Rejected.unless(!MailKind.money(kind), Reason.FORBIDDEN, "send S.I.P. with /api/v2/gifts");
        Rejected.unless(MailKind.fromPlayers(kind) || MailKind.duel(kind) || (owner && MailKind.fromOwner(kind)), Reason.INVALID,
                "unknown kind of mail");
        Rejected.unless(!kind.equals(MailKind.TO_DEVELOPER)
                || (rules.chatOpen() && !social.chatOff(from)), Reason.FORBIDDEN, "chat is off");
        Rejected.unless(rules.perSender().tryAcquire(from), Reason.TOO_MANY, "slow_down");
        if (MailKind.duel(kind)) {
            duels.move(from, to, kind, body.path("data"));
            return;
        }
        social.requireReachable(from, to);
        JsonNode data = body.get("data");
        // The owner's payment link must arrive exactly as it is; the mailbox checks where it leads.
        boxes.deliver(to, kind, from, data == null || kind.equals(MailKind.QUOTE) ? data : publicText.clean(data));
    }

    /** Letters from somebody who was blocked after sending them are thrown away. */
    public JsonNode collect(String name) {
        // Players look here every few seconds, so this is where both hear that the time of a duel is up.
        duels.settle(name);
        ArrayNode kept = Json.array();
        boxes.collect(name).forEach(letter -> {
            if (MailKind.tellsOfMoney(Json.text(letter, "type")) || !social.apart(name, Json.text(letter, "from"))) {
                kept.add(letter);
            }
        });
        return kept;
    }

    /** Moves the money first. The letter only tells the other game about it. */
    public JsonNode gift(String from, JsonNode body) {
        String to = Json.text(body, "to");
        String kind = body.has("kind") ? Json.text(body, "kind") : MailKind.GIFT;
        Rejected.unless(MailKind.money(kind), Reason.INVALID, "unknown kind of gift");
        Rejected.unless(rules.perSender().tryAcquire(from), Reason.TOO_MANY, "slow_down");
        social.requireReachable(from, to);
        WalletService.Transfer done = wallets.transfer(from, to, kind, body);
        if (!done.repeated()) tell(from, to, kind, body);
        return done.answer();
    }

    private void tell(String from, String to, String kind, JsonNode body) {
        ObjectNode data = body.path("data").isObject() ? (ObjectNode) publicText.clean(body.get("data")) : Json.object();
        data.set("amount", body.get("amount"));
        data.put("currency", body.has("currency") ? Json.text(body, "currency") : "sip").put("alreadyInWallet", true);
        tellOfMoney(from, to, kind, data);
    }

    /** For money that has already arrived. */
    public void tellOfMoney(String from, String to, String kind, ObjectNode data) {
        tellOf(from, to, kind, data);
    }

    /** For something that has already happened: a missing letter must not make the sender think it failed. */
    public void tellOf(String from, String to, String kind, ObjectNode data) {
        try {
            boxes.deliver(to, kind, from, data);
        } catch (Rejected full) {
            LOG.warn("a letter could not be delivered: {}", full.error());
        }
    }
}
