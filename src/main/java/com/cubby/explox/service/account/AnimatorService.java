package com.cubby.explox.service.account;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.AnimatorRepository;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.util.Optional;

/** Animator projects live apart from game saves so neither can overwrite the other. */
public final class AnimatorService {
    private final AnimatorRepository projects;
    private final Clock clock;

    public AnimatorService(AnimatorRepository projects, Clock clock) {
        this.projects = projects;
        this.clock = clock;
    }

    public JsonNode load(String name) {
        return projects.find(name).orElseGet(Json::object);
    }

    public void save(String name, Optional<JsonNode> body) {
        Rejected.unless(!name.isEmpty() && name.length() <= 100 && body.isPresent()
                && body.get().isContainerNode() && Json.storable(body.get(), 80), Reason.INVALID);
        projects.save(name, body.get(), clock.millis());
    }
}
