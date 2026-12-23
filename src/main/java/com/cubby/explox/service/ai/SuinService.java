package com.cubby.explox.service.ai;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.gateway.ChatModelGateway;
import com.cubby.explox.gateway.ImageGateway;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Suin's chat and pictures. Both check what goes in and what comes out, or stay switched off. */
public final class SuinService {
    static final String SYSTEM = "You are Suin, a friendly, honest chatbot used by kids and families on the Cubby "
            + "Explosion website. Keep answers short (under 120 words), simple and kind. Be accurate; if you are not "
            + "sure, say so. Never give instructions for hacking, stealing, weapons, drugs, self-harm or anything "
            + "dangerous, never produce adult content, and never ask for passwords or personal details. If someone "
            + "seems upset or in danger, be caring and tell them to talk to a trusted grown-up. Do not claim to be a "
            + "person.";
    private static final int MAX_HISTORY = 6;

    /** A part is empty when the server has not been given the keys it needs. */
    public record Chat(ChatModelGateway model, AiGuard guard) {}

    /** @param failure the error the game is told when no picture could be made */
    public record Pictures(ImageGateway images, AiGuard guard, String failure) {}

    private final Optional<Chat> chat;
    private final Optional<Pictures> pictures;

    public SuinService(Optional<Chat> chat, Optional<Pictures> pictures) {
        this.chat = chat;
        this.pictures = pictures;
    }

    public JsonNode chat(JsonNode body, String client) {
        Chat c = chat.orElseThrow(() -> new Rejected(Reason.UNAVAILABLE, "not_configured"));
        String text = tidy(Json.text(body, "text"), 500);
        Rejected.unless(text.length() >= 2, Reason.INVALID, "bad_prompt");
        List<ChatModelGateway.Turn> turns = history(body.path("history"));
        turns.add(new ChatModelGateway.Turn("user", text));
        c.guard().reserve(client, "daily_limit", "rate_limited");
        // The history comes from the browser too, so it is checked along with the new message.
        String sent = String.join("\n", turns.stream().map(ChatModelGateway.Turn::content).toList());
        blocked(AiGuard.upstream("moderation_failed", () -> c.guard().unsafe(sent)));
        String reply = AiGuard.upstream("chat_failed", () -> c.model().reply(SYSTEM, turns, 400)).strip();
        Rejected.unless(!reply.isEmpty(), Reason.UPSTREAM, "chat_failed");
        String shown = reply.substring(0, Math.min(2000, reply.length()));
        blocked(AiGuard.upstream("moderation_failed", () -> c.guard().unsafe(shown)));
        return Json.object().put("ok", true).put("reply", shown).put("model", c.model().model());
    }

    public JsonNode image(JsonNode body, String client) {
        String prompt = tidy(Json.text(body, "prompt"), 300);
        Rejected.unless(prompt.length() >= 3, Reason.INVALID, "bad_prompt");
        Pictures p = pictures.orElseThrow(() -> new Rejected(Reason.UNAVAILABLE, "not_configured"));
        p.guard().reserve(client, "daily_limit", "rate_limited");
        blocked(AiGuard.upstream("moderation_failed", () -> p.guard().unsafe(prompt)));
        ImageGateway.Picture picture = AiGuard.upstream(p.failure(), () -> p.images().draw(prompt));
        blocked(picture.refused());
        blocked(AiGuard.upstream("moderation_failed", () -> p.guard().unsafeImage(picture.dataUrl())));
        var answer = Json.object().put("ok", true).put("via", picture.via());
        if (picture.model() != null) answer.put("model", picture.model());
        return answer.put("image", picture.dataUrl());
    }

    private static void blocked(boolean unsafe) {
        Rejected.unless(!unsafe, Reason.REFUSED, "blocked");
    }

    private static List<ChatModelGateway.Turn> history(JsonNode sent) {
        List<ChatModelGateway.Turn> turns = new ArrayList<>();
        for (int i = Math.max(0, sent.size() - MAX_HISTORY); sent.isArray() && i < sent.size(); i++) {
            String role = sent.get(i).path("role").asText();
            JsonNode content = sent.get(i).path("content");
            if ((role.equals("user") || role.equals("assistant")) && content.isTextual()) {
                String text = content.asText();
                turns.add(new ChatModelGateway.Turn(role, text.substring(0, Math.min(500, text.length()))));
            }
        }
        return turns;
    }

    private static String tidy(String s, int max) {
        String t = s.replaceAll("\\s+", " ").strip();
        return t.substring(0, Math.min(max, t.length()));
    }
}
