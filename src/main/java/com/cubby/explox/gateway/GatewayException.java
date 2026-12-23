package com.cubby.explox.gateway;

/** An outside service failed or could not be reached. The message is for logs only, never for players. */
public final class GatewayException extends RuntimeException {
    public GatewayException(String message) {
        super(message);
    }

    public GatewayException(String message, Throwable cause) {
        super(message, cause);
    }
}
