package com.cubby.explox.gateway;

/** A safety check. Throws {@link GatewayException} when it cannot answer, so callers fail closed. */
public interface ModerationGateway {
    boolean flagsText(String text);

    boolean flagsImage(String dataUrl);
}
