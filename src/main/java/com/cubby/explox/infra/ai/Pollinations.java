package com.cubby.explox.infra.ai;

import com.cubby.explox.gateway.GatewayException;
import com.cubby.explox.gateway.ImageGateway;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

/** The free picture service. Its pictures must still pass the safety check before anyone sees them. */
public final class Pollinations implements ImageGateway {
    public static final String BASE = "https://image.pollinations.ai/";
    private static final int SMALLEST_PICTURE = 2_000;
    private static final int LARGEST_PICTURE = 5_000_000;

    private final JsonHttp http = new JsonHttp();
    private final SecureRandom random = new SecureRandom();
    private final String base;

    public Pollinations(String base) {
        this.base = base;
    }

    @Override
    public Picture draw(String prompt) {
        String clean = prompt.replaceAll("[^A-Za-z0-9 ,'-]", " ").replaceAll("\\s+", " ").strip();
        String styled = clean + ", children storybook illustration, colorful cartoon, friendly, wearing clothes, "
                + "family-friendly, safe for kids, high quality";
        String url = base + "prompt/" + URLEncoder.encode(styled, StandardCharsets.UTF_8).replace("+", "%20")
                + "?width=768&height=512&nologo=true&safe=true&seed=" + random.nextInt(1_000_000_000);
        // Best model first; if its free quota is used up, the standard one.
        for (String model : List.of("flux", "")) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url + (model.isEmpty() ? "" : "&model=" + model)))
                    .timeout(Duration.ofSeconds(70)).header("User-Agent", "ExploxSuin/1.0").build();
            try {
                HttpResponse<byte[]> r = http.send(request);
                String type = r.headers().firstValue("content-type").orElse("").split(";")[0];
                int size = r.body().length;
                if (r.statusCode() == 200 && type.matches("image/(jpeg|png)") && size >= SMALLEST_PICTURE
                        && size <= LARGEST_PICTURE) {
                    String data = "data:" + type + ";base64," + Base64.getEncoder().encodeToString(r.body());
                    return new Picture(data, "pollinations", model.isEmpty() ? "standard" : model, false);
                }
            } catch (GatewayException e) {
                if (model.isEmpty()) throw e;
                org.slf4j.LoggerFactory.getLogger(Pollinations.class).info("first picture model failed");
            }
        }
        throw new GatewayException("no picture from either model");
    }
}
