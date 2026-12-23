package com.cubby.explox.gateway;

public interface ImageGateway {
    /** @param refused the service declined the prompt; dataUrl is then null */
    record Picture(String dataUrl, String via, String model, boolean refused) {}

    Picture draw(String prompt);
}
