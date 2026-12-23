package com.cubby.explox.app;

import com.cubby.explox.infra.http.WarmUp;
import java.time.Clock;
import java.util.List;
import java.util.Map;

/**
 * Starts a throwaway in-memory server, asks it a few things and stops. The image build runs this so Java can
 * record which classes a start needs, which makes a sleeping server wake faster.
 */
final class TrainingRun {
    private TrainingRun() {}

    static void run() throws Exception {
        Config config = Config.from(Map.of("EXPLOX_STORE", "memory", "PORT", "0"));
        try (Application app = new Application(config, Backends.from(config), Clock.systemUTC())) {
            app.start();
            WarmUp.get(app.port(), List.of("/api/health", "/api/leaderboard", "/api/land", "/api/bosses",
                    "/api/event", "/api/v2/me"));
        }
    }
}
