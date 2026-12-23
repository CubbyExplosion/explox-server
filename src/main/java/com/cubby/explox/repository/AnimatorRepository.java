package com.cubby.explox.repository;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Optional;

public interface AnimatorRepository {
    Optional<JsonNode> find(String name);

    void save(String name, JsonNode projects, long now);
}
