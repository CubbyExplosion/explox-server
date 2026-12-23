package com.cubby.explox.service.ai;

import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.gateway.GatewayException;
import com.cubby.explox.gateway.ModerationGateway;

/** What every AI feature shares: spending limits first, then a safety check that fails closed. */
public final class AiGuard {
    private final ModerationGateway moderation;
    private final RateLimiter perClient;
    private final DailyQuota daily;

    public AiGuard(ModerationGateway moderation, RateLimiter perClient, DailyQuota daily) {
        this.moderation = moderation;
        this.perClient = perClient;
        this.daily = daily;
    }

    /** Reserved before any outside call, so many requests at once cannot all slip under the limit. */
    void reserve(String client, String dailyMessage, String clientMessage) {
        Rejected.unless(perClient.tryAcquire(client), Reason.TOO_MANY, clientMessage);
        Rejected.unless(daily.take(), Reason.TOO_MANY, dailyMessage);
    }

    /** True when the text must not be used. */
    boolean unsafe(String text) {
        return moderation.flagsText(text);
    }

    boolean unsafeImage(String dataUrl) {
        return moderation.flagsImage(dataUrl);
    }

    /** Runs an AI step, turning a failed outside service into the given error. */
    static <T> T upstream(String error, java.util.function.Supplier<T> step) {
        try {
            return step.get();
        } catch (GatewayException e) {
            org.slf4j.LoggerFactory.getLogger(AiGuard.class).warn("AI call failed: {}", e.getMessage());
            throw new Rejected(Reason.UPSTREAM, error);
        }
    }
}
