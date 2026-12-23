package com.cubby.explox.web;

import com.cubby.explox.domain.Json;
import com.cubby.explox.service.ai.SuinService;
import com.cubby.explox.service.ai.TutorService;

public final class AiRoutes implements Routes {
    private final SuinService suin;
    private final TutorService tutor;

    public AiRoutes(SuinService suin, TutorService tutor) {
        this.suin = suin;
        this.tutor = tutor;
    }

    @Override
    public void register(Router r) {
        r.post("/api/suin/chat", c -> Reply.ok(suin.chat(c.object(), c.client())));
        r.post("/api/suin/image", c -> Reply.ok(suin.image(c.object(), c.client())));
        r.get("/api/printlab/status", c -> Reply.ok(Json.object().put("ok", true).put("enabled", tutor.enabled())));
        r.post("/api/printlab/chat", c -> Reply.ok(tutor.chat(c.json(Call.SMALL_BODY), c.client())));
        r.unknownUnder("/api/printlab/");
    }
}
