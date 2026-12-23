package com.cubby.explox.service.ai;

import com.cubby.explox.domain.ChatFilter;
import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.gateway.ChatModelGateway;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The Print Lab helper. Off until a parent switches it on and both keys are set. */
public final class TutorService {
    static final String SYSTEM = String.join(" ",
            "You are Print Lab Helper, a friendly teacher and brainstorming buddy for a young person who loves games and 3D printing.",
            "Explain things simply and accurately, in short answers (usually under 150 words), with a little fun. Use examples about games, blocks, tanks and inventions when they help.",
            "You help with 3D printing, designing models, game ideas, maths, science, reading and learning in general. Brainstorm (\"imagine\") with them by asking one question at a time and building on their ideas.",
            "If you are not sure about a fact, say so. Never invent facts, numbers, links or sources.",
            "Keep everything family-friendly. Do not discuss sexual or romantic content, drugs, gambling, or real violence and gore; kindly say you cannot help with that and offer a safe idea instead.",
            "Safety first: for hot printers, tools, chemicals, electricity or anything risky, tell them to have an adult with them.",
            "Never ask for or accept personal information (real name, age, school, address, phone, email, photos, passwords or keys). If they share some, tell them not to share it and to tell a parent. If anyone online is pressuring them or asking them to keep secrets, tell them to stop replying and tell a parent straight away.",
            "Never help with spending money or signing up for accounts; say a parent must do that.");
    private static final String SORRY = "The helper could not answer right now. Try again in a moment.";
    private static final String OFF_TOPIC = "Let's talk about something else. What would you like to make?";

    public record Helper(ChatModelGateway model, AiGuard guard) {}

    private final Optional<Helper> helper;
    private final ChatFilter filter;

    public TutorService(Optional<Helper> helper, ChatFilter filter) {
        this.helper = helper;
        this.filter = filter;
    }

    public boolean enabled() {
        return helper.isPresent();
    }

    public JsonNode chat(Optional<JsonNode> body, String client) {
        Helper h = helper.orElseThrow(() -> new Rejected(Reason.UNAVAILABLE, "The chat helper is not turned on yet."));
        List<ChatModelGateway.Turn> turns = turns(body.map(b -> b.path("messages")).orElse(null));
        Rejected.unless(!turns.isEmpty() && turns.getLast().role().equals("user"), Reason.INVALID,
                "Type a question first.");
        h.guard().reserve(client, "The helper is resting for today. Try again tomorrow!",
                "You asked a lot of questions! Take a break and try again in a while.");
        String sent = String.join("\n", turns.stream().map(ChatModelGateway.Turn::content).toList());
        if (AiGuard.upstream(SORRY, () -> h.guard().unsafe(sent))) return answer(OFF_TOPIC);
        String reply = AiGuard.upstream(SORRY, () -> h.model().reply(SYSTEM, turns, 500)).strip();
        if (reply.isEmpty()) return answer("Hmm, I do not have an answer for that. Can you ask it another way?");
        String shown = reply.substring(0, Math.min(3000, reply.length()));
        boolean bad = AiGuard.upstream(SORRY, () -> h.guard().unsafe(shown)) || !filter.isClean(shown);
        return answer(bad ? OFF_TOPIC : shown);
    }

    private static JsonNode answer(String reply) {
        return Json.object().put("ok", true).put("reply", reply);
    }

    /** The last ten messages, starting with one from the player. */
    private static List<ChatModelGateway.Turn> turns(JsonNode sent) {
        List<ChatModelGateway.Turn> turns = new ArrayList<>();
        if (sent == null || !sent.isArray()) return turns;
        for (int i = Math.max(0, sent.size() - 10); i < sent.size(); i++) {
            String role = sent.get(i).path("role").asText().equals("assistant") ? "assistant" : "user";
            String content = Json.text(sent.get(i), "content");
            content = content.substring(0, Math.min(1000, content.length()));
            if (!content.isBlank()) turns.add(new ChatModelGateway.Turn(role, content));
        }
        while (!turns.isEmpty() && !turns.getFirst().role().equals("user")) turns.removeFirst();
        return turns;
    }
}
