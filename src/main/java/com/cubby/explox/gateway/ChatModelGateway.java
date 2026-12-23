package com.cubby.explox.gateway;

import java.util.List;

public interface ChatModelGateway {
    record Turn(String role, String content) {}

    String model();

    /** The reply text, possibly empty. */
    String reply(String system, List<Turn> turns, int maxTokens);
}
