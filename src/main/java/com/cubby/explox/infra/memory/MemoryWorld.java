package com.cubby.explox.infra.memory;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.cubby.explox.repository.Change;
import com.cubby.explox.repository.WalletRepository;
import com.cubby.explox.repository.WorldRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

public final class MemoryWorld implements WorldRepository {
    private final Map<String, JsonNode> docs = new HashMap<>();

    @Override
    public synchronized Optional<JsonNode> read(String doc) {
        return Optional.ofNullable(docs.get(doc)).map(JsonNode::deepCopy);
    }

    @Override
    public synchronized <R> R compute(String doc, String key, Function<JsonNode, Change<R>> update) {
        JsonNode whole = docs.get(doc);
        JsonNode current = key == null || whole == null ? whole : whole.get(key);
        Change<R> change = update.apply(current == null ? null : current.deepCopy());
        if (!change.write()) return change.result();
        JsonNode value = change.value() == null ? null : change.value().deepCopy();
        if (key == null) {
            if (value == null) docs.remove(doc);
            else docs.put(doc, value);
        } else if (value != null) {
            ((ObjectNode) docs.computeIfAbsent(doc, d -> Json.object())).set(key, value);
        } else if (whole != null) {
            ((ObjectNode) whole).remove(key);
        }
        return change.result();
    }

    /** All of them or, when one finds something unexpected, none. */
    synchronized void swap(List<WalletRepository.Swap> swaps) {
        for (WalletRepository.Swap s : swaps) {
            JsonNode whole = docs.get(s.doc());
            Rejected.unless(Objects.equals(whole == null ? null : whole.get(s.key()), s.expected()), Reason.CONFLICT,
                    "somebody else was faster");
        }
        for (WalletRepository.Swap s : swaps) {
            compute(s.doc(), s.key(), old -> s.next() == null ? Change.remove(null) : Change.put(s.next(), null));
        }
    }

    @Override
    public synchronized void append(String doc, JsonNode item, int max) {
        ArrayNode list = (ArrayNode) docs.computeIfAbsent(doc, d -> Json.array());
        list.add(item.deepCopy());
        while (list.size() > max) list.remove(0);
    }

    @Override
    public synchronized void remove(String doc, Collection<String> keys) {
        if (docs.get(doc) instanceof ObjectNode map) map.remove(keys);
    }
}
