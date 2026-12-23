package com.cubby.explox.repository;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Collection;
import java.util.Optional;
import java.util.function.Function;

/** Shared state: named documents, each holding one value (usually a map). */
public interface WorldRepository {
    Optional<JsonNode> read(String doc);

    /**
     * Atomically updates one entry of a document, or the whole value when {@code key} is null. The function is
     * given the current value (null if absent) and may run more than once, so it must have no side effects.
     */
    <R> R compute(String doc, String key, Function<JsonNode, Change<R>> update);

    /** Appends to a list document, keeping only the newest {@code max}. */
    void append(String doc, JsonNode item, int max);

    void remove(String doc, Collection<String> keys);
}
