package com.cubby.explox.domain;

import java.net.URI;
import java.net.URISyntaxException;

/** The page Stripe sends the player back to: web addresses only, without its query. */
public final class ReturnUrl {
    private ReturnUrl() {}

    public static String base(String url) {
        String base = url.split("[?#]", 2)[0];
        try {
            URI u = new URI(base);
            String scheme = u.getScheme();
            boolean web = "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
            Rejected.unless(web && u.getHost() != null && base.length() <= 500, Reason.INVALID, "bad return address");
            return base;
        } catch (URISyntaxException e) {
            throw new Rejected(Reason.INVALID, "bad return address");
        }
    }
}
