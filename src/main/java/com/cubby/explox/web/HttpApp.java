package com.cubby.explox.web;

import com.cubby.explox.domain.Json;
import com.cubby.explox.domain.RateLimiter;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import org.eclipse.jetty.http.UriCompliance;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Jetty, and what every request has in common: CORS, the overall rate limit and turning rules into statuses. */
public final class HttpApp implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(HttpApp.class);

    private final Server server;
    private final ServerConnector connector;
    private static final Set<String> NAMED_IN_PATH = Set.of("user", "animator", "entitlements", "visit");

    private final Router router;
    private final ClientAddress addresses;
    private final RateLimiter overall;

    public HttpApp(int port, ClientAddress addresses, RateLimiter overall, boolean oldRoutesOpen,
                   List<Routes> routes) {
        this.router = new Router(oldRoutesOpen);
        this.addresses = addresses;
        this.overall = overall;
        routes.forEach(r -> r.register(router));
        QueuedThreadPool threads = new QueuedThreadPool();
        threads.setVirtualThreadsExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server = new Server(threads);
        HttpConfiguration http = new HttpConfiguration();
        http.setSendServerVersion(false);
        // Account names travel inside the path and may contain an encoded slash. No path ever names a file.
        http.setUriCompliance(UriCompliance.UNSAFE);
        connector = new ServerConnector(server, new HttpConnectionFactory(http));
        connector.setPort(port);
        connector.setIdleTimeout(60_000);
        // Node's default. Java's is 50, which refuses connections when many players poll at once.
        connector.setAcceptQueueSize(511);
        server.addConnector(connector);
        server.setHandler(new Handler.Abstract() {
            @Override
            public boolean handle(Request request, Response response, Callback callback) {
                serve(request, response, callback);
                return true;
            }
        });
    }

    public void start() throws Exception {
        server.start();
    }

    public int port() {
        return connector.getLocalPort();
    }

    @Override
    public void close() throws Exception {
        server.stop();
    }

    private void serve(Request request, Response response, Callback callback) {
        response.getHeaders().put("Access-Control-Allow-Origin", "*");
        response.getHeaders().put("Access-Control-Allow-Methods", "GET,POST,DELETE,OPTIONS");
        response.getHeaders().put("Access-Control-Allow-Headers", "Content-Type,Authorization,If-Match");
        response.getHeaders().put("Access-Control-Expose-Headers", "ETag");
        // Games ask often; without this every signed-in request would be sent twice.
        response.getHeaders().put("Access-Control-Max-Age", "7200");
        response.getHeaders().put("X-Content-Type-Options", "nosniff");
        response.getHeaders().put("Cache-Control", "no-store");
        try {
            switch (answer(request)) {
                case Reply.Value v -> write(response, callback, v);
                case Reply.Page page -> show(response, callback, page);
                case Reply.Live live -> stream(response, callback, live);
            }
        } catch (Exception e) {
            LOG.warn("request failed: {}", e.toString());
            callback.failed(e);
        }
    }

    private Reply answer(Request request) {
        try {
            if (request.getMethod().equals("OPTIONS")) return Reply.status(204, null);
            Call call = new Call(request, clientOf(request), "");
            // The host's health checks and the payment service must never be turned away.
            boolean exempt = call.path().equals("/api/health") || call.path().equals("/api/checkout/webhook");
            Rejected.unless(exempt || overall.tryAcquire(call.client()), Reason.TOO_MANY, "slow_down");
            return router.route(call);
        } catch (Rejected r) {
            return refusal(r);
        } catch (RuntimeException e) {
            // Details stay in the log: the old server sent error text to the caller.
            LOG.error("error serving {} {}", request.getMethod(), withoutNames(request.getHttpURI().getPath()), e);
            return Reply.status(500, Json.object().put("error", "server error"));
        }
    }

    /** Player names stay out of the log. */
    static String withoutNames(String path) {
        String[] parts = path == null ? new String[0] : path.split("/");
        for (int i = 1; i < parts.length; i++) if (NAMED_IN_PATH.contains(parts[i - 1])) parts[i] = "-";
        return String.join("/", parts);
    }

    private String clientOf(Request request) {
        String socket = request.getConnectionMetaData().getRemoteSocketAddress() instanceof InetSocketAddress a
                ? a.getHostString() : "unknown";
        String trusted = addresses.trustedHeader().isEmpty() ? null
                : request.getHeaders().get(addresses.trustedHeader());
        List<String> forwarded = request.getHeaders().getValuesList("X-Forwarded-For");
        return addresses.of(trusted, forwarded.isEmpty() ? null : String.join(",", forwarded), socket);
    }

    private static Reply refusal(Rejected r) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        if (r.error() != null) body.put("error", r.error());
        body.putAll(r.extra());
        return Reply.status(status(r.reason()), body);
    }

    private static int status(Reason reason) {
        return switch (reason) {
            case INVALID -> 400;
            case NOT_SIGNED_IN -> 401;
            case NOT_PAID -> 402;
            case FORBIDDEN -> 403;
            case NOT_FOUND -> 404;
            case CONFLICT -> 409;
            case GONE -> 410;
            case CHANGED -> 412;
            case TOO_LARGE -> 413;
            case TOO_MANY -> 429;
            case FAILED -> 500;
            case UPSTREAM -> 502;
            case UNAVAILABLE -> 503;
            case REFUSED -> 200;
        };
    }

    private static void write(Response response, Callback callback, Reply.Value reply) {
        int status = reply.status();
        response.setStatus(status);
        if (reply.version() != null) response.getHeaders().put("ETag", "\"" + reply.version() + "\"");
        response.getHeaders().put("Content-Type", "application/json");
        if (status == 401) response.getHeaders().put("WWW-Authenticate", "Bearer");
        if (status == 204) {
            callback.succeeded();
            return;
        }
        byte[] bytes = Json.write(reply.body()).getBytes(StandardCharsets.UTF_8);
        response.write(true, ByteBuffer.wrap(bytes), callback);
    }

    private static void show(Response response, Callback callback, Reply.Page page) {
        response.setStatus(200);
        response.getHeaders().put("Content-Type", "text/html; charset=utf-8");
        response.getHeaders().put("Content-Security-Policy", "default-src 'none'; style-src '" + page.styleHash()
                + "'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
        response.getHeaders().put("X-Frame-Options", "DENY");
        response.getHeaders().put("Referrer-Policy", "no-referrer");
        response.write(true, ByteBuffer.wrap(page.html().getBytes(StandardCharsets.UTF_8)), callback);
    }

    private static void stream(Response response, Callback callback, Reply.Live live) throws IOException {
        response.setStatus(200);
        response.getHeaders().put("Content-Type", "text/event-stream");
        response.getHeaders().put("Cache-Control", "no-cache");
        response.getHeaders().put("X-Accel-Buffering", "no");
        try (OutputStream out = Content.Sink.asOutputStream(response)) {
            live.session().accept(new EventStream(out));
        }
        callback.succeeded();
    }
}
