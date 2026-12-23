package com.cubby.explox.repository;

import com.fasterxml.jackson.databind.JsonNode;

/** What an atomic update wants done, and what it reports back. A null value with write set removes the entry. */
public record Change<R>(boolean write, JsonNode value, R result) {
    public static <R> Change<R> keep(R result) {
        return new Change<>(false, null, result);
    }

    public static <R> Change<R> put(JsonNode value, R result) {
        return new Change<>(true, value, result);
    }

    public static <R> Change<R> remove(R result) {
        return new Change<>(true, null, result);
    }
}
