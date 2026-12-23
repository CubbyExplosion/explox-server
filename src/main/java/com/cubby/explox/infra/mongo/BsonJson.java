package com.cubby.explox.infra.mongo;

import com.cubby.explox.domain.Json;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import org.bson.Document;

/** JSON to database values and back. Numbers keep the types the Node driver would have stored. */
final class BsonJson {
    private BsonJson() {}

    static Object of(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (n.isObject()) {
            Document d = new Document();
            n.properties().forEach(e -> d.put(e.getKey(), of(e.getValue())));
            return d;
        }
        if (n.isArray()) {
            List<Object> list = new ArrayList<>(n.size());
            n.forEach(v -> list.add(of(v)));
            return list;
        }
        if (n.isBoolean()) return n.booleanValue();
        if (n.isNumber()) {
            if (n.canConvertToInt() && n.isIntegralNumber()) return n.intValue();
            if (n.isIntegralNumber() && n.canConvertToLong()) return n.longValue();
            return n.doubleValue();
        }
        return n.asText();
    }

    static JsonNode json(Object v) {
        var nodes = Json.MAPPER.getNodeFactory();
        return switch (v) {
            case null -> nodes.nullNode();
            case Document d -> {
                ObjectNode o = Json.object();
                d.forEach((k, x) -> o.set(k, json(x)));
                yield o;
            }
            case List<?> list -> {
                ArrayNode a = Json.array();
                list.forEach(x -> a.add(json(x)));
                yield a;
            }
            case Boolean b -> nodes.booleanNode(b);
            case Integer i -> nodes.numberNode(i);
            case Long l -> nodes.numberNode(l);
            case Double d -> Json.num(d);
            case Date date -> nodes.numberNode(date.getTime());
            default -> nodes.textNode(v.toString());
        };
    }

    static Long asLong(Object v) {
        return v instanceof Number n ? n.longValue() : null;
    }
}
