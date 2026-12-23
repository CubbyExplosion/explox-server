package com.cubby.explox.domain;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.Optional;

/** The one JSON mapper, plus readers that keep the old JavaScript meaning of client values. */
public final class Json {
    public static final ObjectMapper MAPPER = new ObjectMapper();

    private Json() {}

    public static ObjectNode object() {
        return MAPPER.createObjectNode();
    }

    public static ArrayNode array() {
        return MAPPER.createArrayNode();
    }

    public static JsonNode of(Object value) {
        return MAPPER.valueToTree(value);
    }

    public static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("value cannot be written as JSON", e);
        }
    }

    /** Empty when the bytes are blank or are not JSON. */
    public static Optional<JsonNode> parse(byte[] bytes) {
        try {
            JsonNode node = MAPPER.readTree(bytes);
            return node == null || node.isMissingNode() ? Optional.empty() : Optional.of(node);
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** Whether the database can hold it: not nested too deeply, and no field name with a zero character. */
    public static boolean storable(JsonNode n, int depth) {
        if (!n.isContainerNode()) return true;
        if (depth == 0) return false;
        for (var e : n.properties()) if (e.getKey().indexOf('\0') >= 0) return false;
        for (JsonNode child : n) if (!storable(child, depth - 1)) return false;
        return true;
    }

    /** JavaScript truthiness: missing, null, false, 0 and "" are all "not given". */
    public static boolean truthy(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) return false;
        if (n.isBoolean()) return n.booleanValue();
        if (n.isNumber()) return n.doubleValue() != 0;
        return !n.isTextual() || !n.textValue().isEmpty();
    }

    /** A string or number as text. Anything else (objects, arrays, null) is "". */
    public static String text(JsonNode parent, String field) {
        JsonNode n = parent == null ? null : parent.get(field);
        return n != null && (n.isTextual() || n.isNumber() || n.isBoolean()) ? n.asText() : "";
    }

    /** A number or numeric string as a finite double, else the fallback. */
    public static double number(JsonNode parent, String field, double fallback) {
        JsonNode n = parent == null ? null : parent.get(field);
        if (n == null) return fallback;
        if (n.isNumber()) return Double.isFinite(n.doubleValue()) ? n.doubleValue() : fallback;
        if (!n.isTextual()) return fallback;
        try {
            double v = Double.parseDouble(n.textValue().trim());
            return Double.isFinite(v) ? v : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** A whole double as an integer node, so 100 is never written as 100.0. */
    public static JsonNode num(double v) {
        return v == Math.rint(v) && Math.abs(v) < 9e15 ? MAPPER.getNodeFactory().numberNode((long) v)
                : MAPPER.getNodeFactory().numberNode(v);
    }
}
