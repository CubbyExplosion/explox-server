package com.cubby.explox.infra.ai;

import com.cubby.explox.domain.Json;
import com.cubby.explox.gateway.ChatModelGateway;
import com.cubby.explox.gateway.GatewayException;
import com.cubby.explox.gateway.ImageGateway;
import com.cubby.explox.gateway.ModerationGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** OpenAI: the safety check, Suin's chat model and its picture model. */
public final class OpenAi implements ModerationGateway, ChatModelGateway, ImageGateway {
    public static final String BASE = "https://api.openai.com/v1/";
    private static final String MODERATOR = "omni-moderation-latest";

    private final JsonHttp http = new JsonHttp();
    private final String base;
    private final Map<String, String> auth;
    private final String chatModel;
    private final String imageModel;

    public OpenAi(String base, String key, String chatModel, String imageModel) {
        this.base = base;
        this.auth = Map.of("Authorization", "Bearer " + key);
        this.chatModel = chatModel;
        this.imageModel = imageModel;
    }

    @Override
    public boolean flagsText(String text) {
        return flagged(Json.of(text));
    }

    @Override
    public boolean flagsImage(String dataUrl) {
        ArrayNode input = Json.array();
        input.addObject().put("type", "image_url").putObject("image_url").put("url", dataUrl);
        return flagged(input);
    }

    private boolean flagged(JsonNode input) {
        ObjectNode body = Json.object().put("model", MODERATOR);
        body.set("input", input);
        JsonHttp.Answer a = http.post(base + "moderations", auth, body, Duration.ofSeconds(15));
        JsonNode flagged = a.body().path("results").path(0).path("flagged");
        // No clear verdict is treated as a failure, never as "safe".
        if (!a.ok() || !flagged.isBoolean()) throw new GatewayException("moderation failed, status " + a.status());
        return flagged.asBoolean();
    }

    @Override
    public String model() {
        return chatModel;
    }

    @Override
    public String reply(String system, List<Turn> turns, int maxTokens) {
        ObjectNode body = Json.object().put("model", chatModel).put("max_tokens", maxTokens).put("temperature", 0.7);
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", system);
        turns.forEach(t -> messages.addObject().put("role", t.role()).put("content", t.content()));
        JsonHttp.Answer a = http.post(base + "chat/completions", auth, body, Duration.ofSeconds(60));
        if (!a.ok()) throw new GatewayException("chat failed, status " + a.status());
        return a.body().path("choices").path(0).path("message").path("content").asText("");
    }

    @Override
    public Picture draw(String prompt) {
        ObjectNode body = Json.object().put("model", imageModel)
                .put("prompt", prompt + ". Friendly, family-safe, colourful illustration suitable for children.")
                .put("n", 1).put("size", "1024x1024");
        // Only the DALL-E models take this; the newer ones always answer in base64.
        if (imageModel.startsWith("dall-e")) body.put("response_format", "b64_json");
        JsonHttp.Answer a = http.post(base + "images/generations", auth, body, Duration.ofSeconds(90));
        String code = a.body().path("error").path("code").asText("");
        if (code.equals("content_policy_violation") || code.equals("moderation_blocked")) {
            return new Picture(null, "openai", null, true);
        }
        String b64 = a.body().path("data").path(0).path("b64_json").asText("");
        if (!a.ok() || b64.isEmpty()) throw new GatewayException("image failed, status " + a.status());
        return new Picture("data:image/png;base64," + b64, "openai", null, false);
    }
}
