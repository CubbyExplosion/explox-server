package com.cubby.explox.domain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.regex.Pattern;

/** Prepares what one player's game sends for other players' screens: every text in it is filtered. */
public final class PublicText {
    private static final int LONGEST = 300;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final ChatFilter filter;

    public PublicText(ChatFilter filter) {
        this.filter = filter;
    }

    /** A cleaned copy. Pictures made by players are left out: nobody has checked them. */
    public JsonNode clean(JsonNode n) {
        return clean("", n);
    }

    private JsonNode clean(String field, JsonNode n) {
        if (n.isTextual()) return Json.of(text(field, n.textValue()));
        if (n.isArray()) {
            ArrayNode list = Json.array();
            n.forEach(v -> list.add(clean(field, v)));
            return list;
        }
        if (n.isObject()) {
            ObjectNode o = Json.object();
            n.properties().forEach(e -> o.set(e.getKey(), clean(e.getKey(), e.getValue())));
            return o;
        }
        return n;
    }

    private String text(String field, String s) {
        if (s.startsWith("data:")) return "";
        // The games' own numbers inside ids look like phone numbers to the filter.
        if ((field.equals("id") || field.endsWith("Id")) && ID.matcher(s).matches()) return s;
        return filter.clean(s.substring(0, Math.min(LONGEST, s.length())));
    }
}
