package com.cubby.explox.web;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * Where the payment page sends players of a game that has no web page of its own. Two fixed pages: nothing from the
 * request appears in them, and they do not claim that a payment arrived, because anybody can open them.
 */
public final class PaymentPages implements Routes {
    public static final String PATH = "/api/v2/payment";

    private final Reply thanks = page("thanks");
    private final Reply cancelled = page("cancelled");

    @Override
    public void register(Router r) {
        r.get(PATH, this::show);
        // The first desktop versions name the server itself as the place to go back to.
        r.get("/", c -> c.query("stripe") == null ? Router.notFound() : show(c));
    }

    private Reply show(Call c) {
        return "cancel".equals(c.query("stripe")) ? cancelled : thanks;
    }

    private static Reply page(String name) {
        String html = read("pages/payment.html").replace("<!--words-->", read("pages/" + name + ".html").strip());
        String style = html.substring(html.indexOf("<style>") + "<style>".length(), html.indexOf("</style>"));
        return new Reply.Page(html, "sha256-" + sha256(style));
    }

    // Without \r, or a checkout with Windows line endings would make the browser's sum differ from this one.
    private static String read(String file) {
        try (InputStream in = PaymentPages.class.getResourceAsStream("/" + file)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r", "");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String sha256(String s) {
        try {
            return Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
