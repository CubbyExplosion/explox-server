package com.cubby.explox.service.social;

import com.cubby.explox.domain.ChatFilter;
import com.cubby.explox.domain.Codes;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;

/**
 * What stands between one player's words and another player's screen, whichever way they go: the owner's switch, the
 * player's own switch, mutes, the filter and the limits. Public chat and messages count together.
 */
public final class TalkRules {
    /** @param open the owner's switch for the whole server */
    public record Limits(boolean open, RateLimiter perSender, RateLimiter perClient) {}

    static final int MAX_TEXT = 10_000;
    private static final int MAX_PLAYER_TEXT = 300;

    private final ChatFilter filter;
    private final Limits limits;
    private final SocialService social;
    private final ModerationService moderation;
    private final Codes codes;
    private final Clock clock;

    public TalkRules(ChatFilter filter, Limits limits, SocialService social, ModerationService moderation, Codes codes,
                     Clock clock) {
        this.filter = filter;
        this.limits = limits;
        this.social = social;
        this.moderation = moderation;
        this.codes = codes;
        this.clock = clock;
    }

    public boolean open() {
        return limits.open();
    }

    /** Whether this player wants to see what others write. */
    public boolean listens(String name) {
        return limits.open() && !social.chatOff(name);
    }

    void requireOpen() {
        Rejected.unless(limits.open(), Reason.UNAVAILABLE, "chat is off");
    }

    public void requireMayTalk(String name) {
        requireOpen();
        Rejected.unless(!social.chatOff(name), Reason.FORBIDDEN, "chat is off");
        moderation.requireNotMuted(name);
    }

    /** What a signed-in player wrote, ready to be shown to others, or the reason why not. */
    public ObjectNode written(String name, JsonNode body, String client) {
        requireMayTalk(name);
        String text = cut(Json.text(body, "text").strip(), MAX_PLAYER_TEXT);
        Rejected.unless(!text.isEmpty(), Reason.INVALID);
        return line(name, name, text, client);
    }

    ObjectNode line(String sender, String shownAs, String text, String client) {
        // Per sender, and per connection because one person can have many names.
        Rejected.unless(limits.perClient().tryAcquire(client) && limits.perSender().tryAcquire(sender),
                Reason.TOO_MANY, "slow_down");
        return Json.object().put("id", codes.hex(8)).put("from", shownAs)
                .put("text", cut(filter.clean(text), MAX_TEXT)).put("ts", clock.millis());
    }

    String cleanName(String name) {
        return filter.clean(name);
    }

    static String cut(String s, int max) {
        return s.substring(0, Math.min(max, s.length()));
    }
}
