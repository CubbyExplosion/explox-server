package com.cubby.explox.infra.ai;

import com.cubby.explox.domain.Json;
import com.cubby.explox.gateway.ChatModelGateway;
import com.cubby.explox.gateway.GatewayException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/** The Print Lab helper's model. */
public final class Anthropic implements ChatModelGateway {
    public static final String BASE = "https://api.anthropic.com/v1/";

    private final JsonHttp http = new JsonHttp();
    private final String base;
    private final Map<String, String> headers;
    private final String model;

    public Anthropic(String base, String key, String model) {
        this.base = base;
        this.headers = Map.of("x-api-key", key, "anthropic-version", "2023-06-01");
        this.model = model;
    }

    @Override
    public String model() {
        return model;
    }

    @Override
    public String reply(String system, List<Turn> turns, int maxTokens) {
        ObjectNode body = Json.object().put("model", model).put("max_tokens", maxTokens).put("system", system);
        ArrayNode messages = body.putArray("messages");
        turns.forEach(t -> messages.addObject().put("role", t.role()).put("content", t.content()));
        JsonHttp.Answer a = http.post(base + "messages", headers, body, Duration.ofSeconds(60));
        if (!a.ok() || !a.body().path("content").isArray()) {
            throw new GatewayException("tutor failed, status " + a.status());
        }
        StringJoiner text = new StringJoiner("\n");
        for (JsonNode part : a.body().get("content")) {
            if (part.path("type").asText().equals("text")) text.add(part.path("text").asText());
        }
        return text.toString();
    }
}
