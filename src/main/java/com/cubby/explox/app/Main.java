package com.cubby.explox.app;

import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        Logger log = LoggerFactory.getLogger(Main.class);
        if (args.length == 1 && args[0].equals("--training-run")) {
            TrainingRun.run();
            return;
        }
        Config config;
        try {
            config = Config.from(System.getenv());
        } catch (IllegalArgumentException e) {
            log.error("Bad settings: {}", e.getMessage());
            System.exit(1);
            return;
        }
        Application app = new Application(config, Backends.from(config), Clock.systemUTC());
        app.start();
        log.info("Explox server listening on port {} ({} store)", app.port(), config.store());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                app.close();
            } catch (Exception e) {
                log.warn("shutdown: {}", e.toString());
            }
        }));
    }
}
