package com.cubby.explox.infra.memory;

import com.cubby.explox.repository.AnimatorRepository;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public final class MemoryAnimator implements AnimatorRepository {
    private final Map<String, JsonNode> projects = new ConcurrentHashMap<>();

    @Override
    public Optional<JsonNode> find(String name) {
        return Optional.ofNullable(projects.get(name)).map(JsonNode::deepCopy);
    }

    @Override
    public void save(String name, JsonNode saved, long now) {
        projects.put(name, saved.deepCopy());
    }
}
