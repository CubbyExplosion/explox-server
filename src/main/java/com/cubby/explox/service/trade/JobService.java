package com.cubby.explox.service.trade;

import com.cubby.explox.domain.Catalogs;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.MailKind;
import com.cubby.explox.domain.Purse;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.domain.Secrets;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WalletRepository.Swap;
import com.cubby.explox.repository.WorldRepository;
import com.cubby.explox.service.live.PostOffice;
import com.cubby.explox.service.social.SocialService;
import com.cubby.explox.service.wallet.WalletService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Players working for players. The whole pay is taken from the employer when a job is offered and kept here. The other
 * player gets it piece by piece for what they hand in, once they have said yes; what is left goes back to the employer
 * when the job is refused, called off or runs out. A job is one of a fixed list: nobody can write words on it.
 */
public final class JobService {
    /**
     * @param changes what one player may do in all
     * @param offers  per employer
     * @param asking  per employer and player, so that nobody is asked over and over
     */
    public record Limits(RateLimiter changes, RateLimiter offers, RateLimiter asking) {}

    /**
     * {@code {id: {request, boss, worker, task, pay, pieces, made, state, until}}}. {@code request} is what the money
     * was set aside under. An ended job stays while its employer has not taken over what was made.
     */
    private static final String JOBS = "player_jobs";
    private static final String OFFERED = "offered";
    private static final String WORKING = "working";
    private static final String OVER = "over";
    private static final String STATE = "state";
    private static final String BOSS = "boss";
    private static final String WORKER = "worker";
    private static final String PIECES = "pieces";
    private static final String MADE = "made";
    private static final String UNTIL = "until";
    private static final String WAGES = "job_pay";
    private static final String BACK = "job_back";
    private static final int MOST_JOBS = 5_000;
    private static final long KEEP_OVER_MS = Duration.ofDays(60).toMillis();
    private static final int TRIES = 8;
    private static final Logger LOG = LoggerFactory.getLogger(JobService.class);

    private final WorldRepository world;
    private final Catalogs.JobRules rules;
    private final WalletService wallets;
    private final SocialService social;
    private final PostOffice post;
    private final Limits limits;
    private final Clock clock;

    public JobService(WorldRepository world, Catalogs.JobRules rules, WalletService wallets, SocialService social,
                      PostOffice post, Limits limits, Clock clock) {
        this.world = world;
        this.rules = rules;
        this.wallets = wallets;
        this.social = social;
        this.post = post;
        this.limits = limits;
        this.clock = clock;
    }

    public JsonNode view(String player) {
        ObjectNode answer = Json.object().put("ok", true).put("open", social.wantsJobs(player));
        ArrayNode hired = answer.putArray("hired");
        ArrayNode work = answer.putArray("work");
        all().properties().forEach(e -> {
            JsonNode job = e.getValue();
            boolean boss = is(job, BOSS, player);
            if (!boss && (!is(job, WORKER, player) || is(job, STATE, OVER))) return;
            Optional<JsonNode> now = mustEnd(job) ? end(e.getKey(), "ended", null) : Optional.of(job);
            now.ifPresent(j -> (boss ? hired : work).add(shown(e.getKey(), j)));
        });
        return answer;
    }

    /** @param body {on}: whether others may offer this player work */
    public JsonNode setOpen(String player, JsonNode body) {
        Rejected.unless(body.path("on").isBoolean(), Reason.INVALID);
        limit(player);
        social.setJobs(player, body.get("on").asBoolean());
        return view(player);
    }

    /** @param body {id, to, task, pay, pieces}, pay being for one piece */
    public JsonNode offer(String boss, JsonNode body) {
        String to = Json.text(body, "to");
        String task = Json.text(body, "task");
        long pay = WalletService.whole(body, "pay");
        long pieces = WalletService.whole(body, PIECES);
        ObjectNode request = Json.object().put("to", to).put("task", task).put("pay", pay).put(PIECES, pieces);
        Optional<JsonNode> done = wallets.repeatedSetAside(boss, request, body);
        if (done.isPresent()) return done.get();
        limit(boss);
        requireGoodOffer(task, pay, pieces);
        Rejected.unless(!boss.equals(to), Reason.INVALID, "that is you");
        social.requireReachable(boss, to);
        Rejected.unless(social.wantsJobs(to), Reason.CONFLICT, "that player takes no jobs at the moment");
        requireRoom(boss, to);
        return setUp(boss, to, request, body);
    }

    private JsonNode setUp(String boss, String to, ObjectNode request, JsonNode body) {
        String pair = Json.array().add(boss).add(to).toString();
        Rejected.unless(limits.asking().tryAcquire(pair), Reason.TOO_MANY, "you asked that player a moment ago");
        Rejected.unless(limits.offers().tryAcquire(boss), Reason.TOO_MANY, "slow_down");
        String under = Json.text(body, "id");
        ObjectNode job = Json.object().put("request", under).put(BOSS, boss).put(WORKER, to);
        job.setAll(request);
        job.remove("to");
        job.put(MADE, 0).put(STATE, OFFERED).put(UNTIL, in(rules.offerHours()));
        String key = Secrets.fingerprint(boss + "/" + under);
        long money = request.get("pay").asLong() * request.get(PIECES).asLong();
        try {
            WalletService.Transfer paid = wallets.setAside(boss, to, money, request, body, List.of(new Swap(JOBS, key, null, job)));
            if (!paid.repeated()) tell(boss, to, "offered", job, 0);
            return paid.answer();
        } catch (Rejected refused) {
            limits.asking().giveBack(pair);
            // The same request may have come twice at once, and the other one was carried out.
            return wallets.repeatedSetAside(boss, request, body).orElseThrow(() -> refused);
        }
    }

    private void requireGoodOffer(String task, long pay, long pieces) {
        Catalogs.Task wanted = rules.tasks().get(task);
        Rejected.unless(wanted != null, Reason.NOT_FOUND, "no such job");
        if (pay < wanted.fair() || pay > rules.mostPay()) {
            throw new Rejected(Reason.INVALID, "that pay is not possible",
                    Map.of("least", wanted.fair(), "most", rules.mostPay()));
        }
        Rejected.unless(pieces >= 1 && pieces <= rules.mostPieces(), Reason.INVALID, "bad amount");
    }

    private void requireRoom(String boss, String to) {
        JsonNode all = all();
        int given = 0;
        int taken = 0;
        for (JsonNode job : all) {
            boolean same = is(job, WORKER, to);
            if (is(job, BOSS, boss)) given++;
            if (same && !is(job, STATE, OVER)) taken++;
            Rejected.unless(!same || !is(job, BOSS, boss) || is(job, STATE, OVER), Reason.CONFLICT,
                    "you have a job with that player already");
        }
        Rejected.unless(given < rules.mostHired(), Reason.CONFLICT, "you have as many workers as you can look after");
        Rejected.unless(taken < rules.mostWork(), Reason.CONFLICT, "that player has enough work already");
        Rejected.unless(all.size() < MOST_JOBS, Reason.UNAVAILABLE, "busy");
    }

    /** @param body {job, yes}. Saying yes twice is saying it once. */
    public JsonNode answer(String worker, JsonNode body) {
        String key = Json.text(body, "job");
        Rejected.unless(body.path("yes").isBoolean(), Reason.INVALID);
        limit(worker);
        JsonNode job = requireMine(key, worker);
        if (!body.get("yes").asBoolean()) {
            Rejected.unless(is(job, STATE, OFFERED), Reason.CONFLICT, "you said yes already");
            end(key, "refused", worker);
            return view(worker);
        }
        boolean news = world.compute(JOBS, key, old -> {
            Rejected.unless(old != null && !is(old, STATE, OVER), Reason.CONFLICT, "that job is over");
            if (is(old, STATE, WORKING)) return Change.keep(false);
            return Change.put(((ObjectNode) old.deepCopy()).put(STATE, WORKING).put(UNTIL, in(rules.workHours())), true);
        });
        if (news) tell(worker, Json.text(job, BOSS), "accepted", job, 0);
        return view(worker);
    }

    /** Hands in work and is paid for it at once. @param body {id, job, count} */
    public JsonNode deliver(String worker, JsonNode body) {
        String key = Json.text(body, "job");
        long count = WalletService.whole(body, "count");
        ObjectNode request = Json.object().put("job", key).put("count", count);
        Optional<JsonNode> done = wallets.repeatedPayment(worker, WAGES, request, body);
        if (done.isPresent()) return done.get();
        limit(worker);
        Rejected.unless(count >= 1 && count <= rules.atOnce(), Reason.INVALID, "bad amount");
        for (int i = 1; ; i++) {
            JsonNode job = requireMine(key, worker);
            Rejected.unless(is(job, STATE, WORKING), Reason.CONFLICT, "say yes to the job first");
            long wanted = job.get(PIECES).asLong() - job.get(MADE).asLong();
            if (count > wanted) {
                throw new Rejected(Reason.CONFLICT, "that is more than they still need", Map.of("left", wanted));
            }
            ObjectNode after = job.deepCopy();
            after.put(MADE, job.get(MADE).asLong() + count);
            if (count == wanted) after.put(STATE, OVER).put(UNTIL, clock.millis() + KEEP_OVER_MS);
            // Earned money goes first, so each piece is paid with what the pieces before it left.
            Purse part = left(job).minus(left(after));
            try {
                WalletService.Transfer paid = wallets.payFromAside(worker, WAGES, part, request, body,
                        List.of(new Swap(JOBS, key, job, after)));
                if (!paid.repeated()) tell(worker, Json.text(job, BOSS), count == wanted ? "finished" : "delivered", job, count);
                return paid.answer();
            } catch (Rejected refused) {
                Optional<JsonNode> other = wallets.repeatedPayment(worker, WAGES, request, body);
                if (other.isPresent()) return other.get();
                if (i >= TRIES || job.equals(all().get(key))) throw refused;
            }
        }
    }

    /** Either of the two calls the job off, or the offer. What is left goes back. Doing it twice is doing it once. */
    public JsonNode stop(String player, JsonNode body) {
        limit(player);
        String key = Json.text(body, "job");
        JsonNode job = all().get(key);
        if (job != null && (is(job, BOSS, player) || is(job, WORKER, player))) end(key, "stopped", player);
        return wallets.view(player);
    }

    /** The employer's game has taken over everything that was made. @param body {job, made} */
    public JsonNode received(String boss, JsonNode body) {
        limit(boss);
        String key = Json.text(body, "job");
        if (all().has(key)) {
            world.compute(JOBS, key, old -> old != null && is(old, BOSS, boss) && is(old, STATE, OVER)
                    && old.get(MADE).asLong() == WalletService.whole(body, MADE) ? Change.remove(null) : Change.keep(null));
        }
        return view(boss);
    }

    /** Ends what has run out, so that the money comes back even when neither of the two looks. */
    public void sweep() {
        for (var e : all().properties()) {
            JsonNode job = e.getValue();
            if (clock.millis() < job.get(UNTIL).asLong()) continue;
            if (is(job, STATE, OVER)) {
                world.compute(JOBS, e.getKey(), old -> job.equals(old) ? Change.remove(null) : Change.keep(null));
            } else {
                try {
                    end(e.getKey(), "ended", null);
                } catch (RuntimeException failed) {
                    // One job that cannot be ended must not keep the others waiting.
                    LOG.error("a job could not be ended", failed);
                }
            }
        }
    }

    private boolean mustEnd(JsonNode job) {
        if (is(job, STATE, OVER)) return false;
        String worker = Json.text(job, WORKER);
        return clock.millis() >= job.get(UNTIL).asLong() || social.apart(Json.text(job, BOSS), worker)
                || (is(job, STATE, OFFERED) && !social.wantsJobs(worker));
    }

    /**
     * Ends a job and gives back what is left, in one step.
     *
     * @param by who ended it, or null when nobody did
     * @return the job as it stays for its employer, or empty when nothing of it is left
     */
    private Optional<JsonNode> end(String key, String why, String by) {
        for (int i = 1; ; i++) {
            JsonNode job = all().get(key);
            if (job == null || is(job, STATE, OVER)) return Optional.ofNullable(job);
            JsonNode after = job.get(MADE).asLong() == 0 ? null
                    : ((ObjectNode) job.deepCopy()).put(STATE, OVER).put(UNTIL, clock.millis() + KEEP_OVER_MS);
            String boss = Json.text(job, BOSS);
            String worker = Json.text(job, WORKER);
            try {
                // A job ends only once, so its own key is the id.
                WalletService.Transfer back = wallets.payFromAside(boss, BACK, left(job), Json.object().put("job", key),
                        Json.object().put("id", key), List.of(new Swap(JOBS, key, job, after)));
                if (!back.repeated()) {
                    if (!boss.equals(by)) tell(worker, boss, why, job, 0);
                    if (!worker.equals(by)) tell(boss, worker, why, job, 0);
                }
                return Optional.ofNullable(after);
            } catch (Rejected refused) {
                if (i >= TRIES || job.equals(all().get(key))) throw refused;
            }
        }
    }

    /** What is still set aside for a job. Earned money is paid out first, bought money last. */
    private Purse left(JsonNode job) {
        Purse all = wallets.wasSetAside(Json.text(job, BOSS), Json.text(job, "request"));
        return all.minus(all.paying(job.get(MADE).asLong() * job.get("pay").asLong()));
    }

    /** A letter with nothing but fixed words and numbers. The other game looks up how things stand by itself. */
    private void tell(String from, String to, String what, JsonNode job, long count) {
        post.tellOf(from, to, MailKind.JOB_NEWS, Json.object().put("what", what).put("task", Json.text(job, "task"))
                .put("count", count));
    }

    private JsonNode requireMine(String key, String worker) {
        JsonNode job = all().get(key);
        Rejected.unless(job != null && is(job, WORKER, worker) && !is(job, STATE, OVER), Reason.CONFLICT, "that job is over");
        if (mustEnd(job)) {
            end(key, "ended", null);
            throw new Rejected(Reason.CONFLICT, "that job is over");
        }
        return job;
    }

    private static ObjectNode shown(String key, JsonNode job) {
        ObjectNode row = Json.object().put("id", key);
        for (String f : List.of(BOSS, WORKER, "task", "pay", PIECES, MADE, STATE, UNTIL)) row.set(f, job.get(f));
        return row;
    }

    private JsonNode all() {
        return world.read(JOBS).orElseGet(Json::object);
    }

    private long in(int hours) {
        return clock.millis() + Duration.ofHours(hours).toMillis();
    }

    private void limit(String player) {
        Rejected.unless(limits.changes().tryAcquire(player), Reason.TOO_MANY, "slow_down");
    }

    private static boolean is(JsonNode job, String field, String value) {
        return Json.text(job, field).equals(value);
    }
}
