package com.cubby.explox.web;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Request;

/** One request, as the endpoints need it. */
public final class Call {
    /** The most an ordinary request may send. */
    static final int SMALL_BODY = 64 * 1024;

    // Hosts that compress answers mark the version as weak.
    private static final Pattern VERSION = Pattern.compile("(?:W/)?\"(\\d{1,18})\"");

    private final Request request;
    private final String client;
    private final String rest;
    private Map<String, String> query;

    Call(Request request, String client, String rest) {
        this.request = request;
        this.client = client;
        this.rest = rest;
    }

    Call withRest(String newRest) {
        return new Call(request, client, newRest);
    }

    String method() {
        return request.getMethod();
    }

    String path() {
        String p = request.getHttpURI().getPath();
        return p == null ? "/" : p;
    }

    /** The caller's address, for rate limits. */
    String client() {
        return client;
    }

    /** For a prefix route: what follows the prefix, still encoded. */
    String rest() {
        return rest;
    }

    String header(String name) {
        return request.getHeaders().get(name);
    }

    /** The sign-in token of a version 2 request, or "". Only ever in this header: addresses end up in logs. */
    String token() {
        String h = header("Authorization");
        return h != null && h.startsWith("Bearer ") ? h.substring("Bearer ".length()).strip() : "";
    }

    /** The version of the save this request may replace, or empty when it does not say. One we never gave is -1. */
    OptionalLong replaces() {
        String h = header("If-Match");
        if (h == null || h.isBlank() || h.strip().equals("*")) return OptionalLong.empty();
        Matcher version = VERSION.matcher(h.strip());
        return OptionalLong.of(version.matches() ? Long.parseLong(version.group(1)) : -1);
    }

    /** A number in the query, 0 when missing. */
    double number(String name) {
        return Json.number(Json.object().put("v", query(name)), "v", 0);
    }

    String query(String name) {
        if (query == null) query = parseQuery(request.getHttpURI().getQuery());
        return query.get(name);
    }

    byte[] body(int max) {
        try (InputStream in = Content.Source.asInputStream(request)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                Rejected.unless(out.size() + n <= max, Reason.TOO_LARGE, "too large");
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    Optional<JsonNode> json(int max) {
        return Json.parse(body(max));
    }

    /** The body as an object; anything else counts as an empty one, so its fields are simply missing. */
    JsonNode object(int max) {
        return json(max).filter(JsonNode::isObject).orElseGet(Json::object);
    }

    JsonNode object() {
        return object(SMALL_BODY);
    }

    /** Decodes a path segment the way the game's encodeURIComponent wrote it ("+" stays "+"). */
    static String decodeSegment(String s) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '%') {
                bytes.writeBytes(String.valueOf(c).getBytes(StandardCharsets.UTF_8));
                continue;
            }
            int hi = i + 2 < s.length() ? Character.digit(s.charAt(i + 1), 16) : -1;
            int lo = hi >= 0 ? Character.digit(s.charAt(i + 2), 16) : -1;
            Rejected.unless(lo >= 0, Reason.INVALID, "bad address");
            bytes.write(hi * 16 + lo);
            i += 2;
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        } catch (CharacterCodingException e) {
            throw new Rejected(Reason.INVALID, "bad address");
        }
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> out = new HashMap<>();
        if (raw == null) return out;
        for (String pair : raw.split("&")) {
            String[] kv = pair.split("=", 2);
            try {
                out.putIfAbsent(URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                        kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "");
            } catch (IllegalArgumentException e) {
                throw new Rejected(Reason.INVALID, "bad address");
            }
        }
        return out;
    }
}
