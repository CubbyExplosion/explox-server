package com.cubby.explox.web;

import java.net.InetAddress;
import java.util.HexFormat;

/**
 * Who is calling. Anyone can write an X-Forwarded-For header, so only the entries added by the host's own
 * proxies count. The old server believed the first entry, which made every rate limit easy to dodge.
 *
 * @param trustedHeader a header the host's proxy always overwrites, or empty
 * @param proxyHops     how many proxies add to X-Forwarded-For; 0 means none, use the connection's address
 */
public record ClientAddress(String trustedHeader, int proxyHops) {
    String of(String headerValue, String forwardedFor, String socket) {
        if (!trustedHeader.isEmpty() && headerValue != null && !headerValue.isBlank()) return cut(headerValue);
        if (proxyHops > 0 && forwardedFor != null && !forwardedFor.isBlank()) {
            String[] chain = forwardedFor.split(",");
            return cut(chain[Math.max(0, chain.length - proxyHops)]);
        }
        return cut(socket);
    }

    private static String cut(String s) {
        String t = s.strip();
        t = t.substring(0, Math.min(64, t.length()));
        return t.indexOf(':') < 0 ? t : network(t);
    }

    /** One home gets a whole /64 of IPv6 addresses, so limits count that and not each address in it. */
    private static String network(String v6) {
        try {
            byte[] a = InetAddress.ofLiteral(v6).getAddress();
            return a.length == 16 ? HexFormat.ofDelimiter(":").formatHex(a, 0, 8) + "/64" : v6;
        } catch (IllegalArgumentException e) {
            // Not an address (perhaps with a port): still one caller, so it is counted as it is written.
            return v6;
        }
    }
}
