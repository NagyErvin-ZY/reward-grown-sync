package dev.rewardlab.syncsoftware.ops;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rewardlab.syncsoftware.json.Json;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Writes the statistics file once each second and once more at the end (SPEC section 9). */
public final class StatsWriter implements Runnable {

    private static final Logger LOG = LoggerFactory.getLogger(StatsWriter.class);
    private static final long PERIOD_MS = 1000;

    private final Path file;
    private final Map<String, RouteMetrics> routes;
    private final Shutdown shutdown;
    private final AtomicLong failureMetrics = new AtomicLong();

    public StatsWriter(Path file, Map<String, RouteMetrics> routes, Shutdown shutdown) {
        this.file = file;
        this.routes = Map.copyOf(routes);
        this.shutdown = shutdown;
    }

    @Override
    public void run() {
        while (!shutdown.requested()) {
            write();
            shutdown.pause(PERIOD_MS);
        }
    }

    /** Replaces the file: the content goes to a temporary file, which is then renamed. */
    public void write() {
        ObjectNode root = Json.newObject();
        ObjectNode all = root.putObject("routes");
        routes.forEach((name, metrics) -> all.set(name, metrics.toJson()));
        try {
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temporary, root.toString());
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failure) {
            failureMetrics.incrementAndGet();
            LOG.warn("the statistics file {} could not be written", file, failure);
        }
    }
}
