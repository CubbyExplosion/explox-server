package com.cubby.explox.service.friends;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.MailKind;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.AccountRepository;
import com.cubby.explox.service.social.People;
import com.cubby.explox.service.social.SocialService;
import com.cubby.explox.service.social.SocialStore;
import com.cubby.explox.service.social.TalkRules;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Friendships between two players who both said yes. A question carries no words. Whoever asks always gets the same
 * answer: they do not learn that the other said no, blocked them, has chat off or does not exist.
 */
public final class FriendService {
    static final int MOST_FRIENDS = 100;
    static final int MOST_ASKED = 20;
    static final int MOST_ASKED_BY = 50;
    private static final long QUESTION_MS = Duration.ofDays(30).toMillis();
    private static final int LONGEST_NAME = 100;

    private final SocialStore store;
    private final SocialService social;
    private final AccountRepository accounts;
    private final TalkRules talk;
    private final Bell bell;
    private final RateLimiter questions;
    private final Clock clock;

    public FriendService(SocialStore store, SocialService social, AccountRepository accounts, TalkRules talk, Bell bell,
                         RateLimiter questions, Clock clock) {
        this.store = store;
        this.social = social;
        this.accounts = accounts;
        this.talk = talk;
        this.bell = bell;
        this.questions = questions;
        this.clock = clock;
    }

    /** Whether both say so, and neither blocked the other. */
    public boolean friends(String one, String other) {
        return store.of(one).has(People.FRIENDS, other) && store.of(other).has(People.FRIENDS, one)
                && !social.apart(one, other);
    }

    /** Everything there is to see for this player: nothing while they have chat off. */
    public JsonNode view(String name) {
        ObjectNode answer = Json.object().put("ok", true).put("open", talk.open());
        ArrayNode friends = answer.putArray("friends");
        ArrayNode asked = answer.putArray("asked");
        ArrayNode askedBy = answer.putArray("askedBy");
        if (!talk.listens(name)) return answer;
        SocialStore.Choices mine = store.of(name);
        mine.list(People.FRIENDS).keySet().stream().filter(other -> friends(name, other))
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .forEach(other -> friends.addObject().put("name", other).put("news", mine.has(People.NEWS, other)));
        waiting(mine, People.ASKED).forEach(asked::add);
        waiting(mine, People.ASKED_BY).filter(other -> !social.apart(name, other)).forEach(askedBy::add);
        return answer;
    }

    public JsonNode ask(String name, JsonNode body) {
        talk.requireMayTalk(name);
        String typed = Json.text(body, "to").strip();
        Rejected.unless(!typed.isEmpty() && typed.length() <= LONGEST_NAME, Reason.INVALID);
        // Children do not type capitals the way the other one did.
        String known = accounts.findName(typed).orElse(null);
        String other = known == null ? typed : known;
        Rejected.unless(!other.equals(name), Reason.INVALID, "that is you");
        Rejected.unless(!social.blocks(name, other), Reason.CONFLICT, "you blocked that player");
        Rejected.unless(questions.tryAcquire(name), Reason.TOO_MANY, "slow_down");
        if (friends(name, other)) return view(name);
        boolean reachable = known != null && !social.apart(name, other);
        if (reachable && fresh(store.of(other).list(People.ASKED).get(name))) {
            agree(name, other);
            return view(name);
        }
        store.update(name, c -> {
            forgetOld(c);
            People.ASKED.put(c, other, clock.millis());
            Rejected.unless(c.path("asked").size() <= MOST_ASKED, Reason.CONFLICT, "too many questions are still open");
            return null;
        });
        if (reachable && passOn(name, other)) bell.ring(other, MailKind.FRIEND_ASK, name);
        return view(name);
    }

    public JsonNode answer(String name, JsonNode body) {
        String other = Json.text(body, "to");
        Rejected.unless(body.path("yes").isBoolean(), Reason.INVALID);
        boolean open = fresh(store.of(name).list(People.ASKED_BY).get(other)) && !social.apart(name, other);
        Rejected.unless(open, Reason.CONFLICT, "that question has run out");
        if (body.get("yes").asBoolean()) {
            talk.requireMayTalk(name);
            agree(name, other);
        } else {
            store.update(name, c -> {
                People.ASKED_BY.drop(c, other);
                People.REFUSED.put(c, other, clock.millis());
                return null;
            });
        }
        return view(name);
    }

    /** Ends a friendship or takes a question back. The other one is not told; the name is only gone from their list. */
    public JsonNode end(String name, JsonNode body) {
        String other = Json.text(body, "name");
        store.update(name, c -> {
            for (People list : new People[] {People.FRIENDS, People.ASKED, People.NEWS}) list.drop(c, other);
            return null;
        });
        SocialStore.Choices theirs = store.of(other);
        if (theirs.has(People.FRIENDS, name) || theirs.has(People.ASKED_BY, name)) {
            store.update(other, c -> {
                for (People list : new People[] {People.FRIENDS, People.ASKED_BY, People.NEWS}) list.drop(c, name);
                return null;
            });
        }
        return view(name);
    }

    /** The other one asked and {@code name} says yes. Nobody becomes a friend whose own question is not there any more. */
    private void agree(String name, String asker) {
        long now = clock.millis();
        Rejected.unless(store.of(name).list(People.FRIENDS).size() < MOST_FRIENDS
                && store.of(asker).list(People.FRIENDS).size() < MOST_FRIENDS, Reason.CONFLICT, "too many friends");
        boolean stillAsked = store.update(asker, c -> {
            if (!fresh(People.ASKED.read(c).get(name))) return false;
            befriend(c, name, now);
            return true;
        });
        if (!stillAsked) {
            store.update(name, c -> {
                People.ASKED_BY.drop(c, asker);
                return null;
            });
            throw new Rejected(Reason.CONFLICT, "that question has run out");
        }
        store.update(name, c -> {
            befriend(c, asker, now);
            return null;
        });
        bell.ring(asker, MailKind.FRIEND_YES, name);
    }

    private static void befriend(ObjectNode choices, String other, long now) {
        for (People list : new People[] {People.ASKED, People.ASKED_BY, People.REFUSED}) list.drop(choices, other);
        People.FRIENDS.put(choices, other, now);
    }

    /** False when nothing new reaches them: they said no before, were asked already or have a full list. */
    private boolean passOn(String from, String to) {
        return store.update(to, c -> {
            forgetOld(c);
            Map<String, Long> askedBy = People.ASKED_BY.read(c);
            if (People.REFUSED.read(c).containsKey(from) || askedBy.containsKey(from) || askedBy.size() >= MOST_ASKED_BY) {
                return false;
            }
            People.ASKED_BY.put(c, from, clock.millis());
            return true;
        });
    }

    private void forgetOld(ObjectNode choices) {
        long since = clock.millis() - QUESTION_MS;
        for (People list : new People[] {People.ASKED, People.ASKED_BY, People.REFUSED}) list.dropOlder(choices, since);
    }

    private Stream<String> waiting(SocialStore.Choices choices, People list) {
        return choices.list(list).entrySet().stream().filter(e -> fresh(e.getValue())).map(Map.Entry::getKey);
    }

    private boolean fresh(Long askedAt) {
        return askedAt != null && clock.millis() - askedAt <= QUESTION_MS;
    }
}
