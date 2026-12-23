package com.cubby.explox.service.shop;

import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.gateway.GatewayException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.function.Supplier;

/** Runs a payment service call; the player is told it failed, only the log is told why. */
public final class Payments {
    private static final Logger LOG = LoggerFactory.getLogger(Payments.class);

    private Payments() {}

    public static <T> T call(String playerError, Supplier<T> call) {
        try {
            return call.get();
        } catch (GatewayException e) {
            LOG.error("payment service call failed: {}", e.getMessage());
            throw new Rejected(Reason.FAILED, playerError);
        }
    }
}
