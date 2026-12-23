package com.cubby.explox.infra.http;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

/** Asks a server on this computer a list of addresses, so that everything a start needs gets loaded. */
public final class WarmUp {
    private WarmUp() {}

    public static void get(int port, List<String> paths) throws IOException, InterruptedException {
        try (HttpClient http = HttpClient.newHttpClient()) {
            for (String path : paths) {
                URI uri = URI.create("http://127.0.0.1:" + port + path);
                http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.discarding());
            }
        }
    }
}
