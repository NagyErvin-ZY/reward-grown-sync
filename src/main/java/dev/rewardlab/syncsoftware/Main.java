package dev.rewardlab.syncsoftware;

import dev.rewardlab.syncsoftware.config.ConfigException;
import dev.rewardlab.syncsoftware.config.ConfigLoader;
import dev.rewardlab.syncsoftware.ops.RouteMetrics;
import dev.rewardlab.syncsoftware.ops.Shutdown;
import dev.rewardlab.syncsoftware.ops.StatsWriter;
import dev.rewardlab.syncsoftware.pipeline.RouteRunner;
import dev.rewardlab.syncsoftware.spec.Config;
import dev.rewardlab.syncsoftware.spec.RouteSpec;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import sun.misc.Signal;
import sun.misc.SignalHandler;

/** Runs all routes of one YAML file until SIGTERM or SIGINT. */
public final class Main {

    /** The time that the routes get to stop after a request. */
    private static final long STOP_WAIT_MS = 6000;

    private Main() {
    }

    public static void main(String[] args) {
        Shutdown shutdown = new Shutdown();
        installSignalHandlers(shutdown);
        Config config = loadConfig(args);
        Map<String, RouteMetrics> metrics = new LinkedHashMap<>();
        List<Thread> threads = new ArrayList<>();
        Endpoints endpoints = new Endpoints(config.connections());
        for (RouteSpec route : config.routes()) {
            RouteMetrics routeMetrics = new RouteMetrics();
            metrics.put(route.name(), routeMetrics);
            Thread thread = new Thread(new RouteRunner(route, endpoints, shutdown, routeMetrics),
                    "route-" + route.name());
            thread.start();
            threads.add(thread);
        }
        Thread statsThread = startStats(config, metrics, shutdown);
        shutdown.awaitRequest();
        long deadline = System.currentTimeMillis() + STOP_WAIT_MS;
        threads.forEach(thread -> joinUntil(thread, deadline));
        if (statsThread != null) {
            joinUntil(statsThread, deadline);
        }
        writeFinalStats(config, metrics, shutdown);
        System.exit(0);
    }

    private static Config loadConfig(String[] args) {
        try {
            if (args.length != 1) {
                throw new ConfigException("the program needs one path to a YAML file");
            }
            return ConfigLoader.load(Path.of(args[0]));
        } catch (ConfigException failure) {
            System.err.println("config error: " + failure.getMessage());
            System.exit(2);
            return null;
        }
    }

    private static void installSignalHandlers(Shutdown shutdown) {
        SignalHandler handler = stopHandler(shutdown);
        Signal.handle(new Signal("TERM"), handler);
        Signal.handle(new Signal("INT"), handler);
    }

    /** The handler of SIGTERM and SIGINT: it requests the stop of every route. */
    static SignalHandler stopHandler(Shutdown shutdown) {
        return signal -> shutdown.request();
    }

    static Thread startStats(Config config, Map<String, RouteMetrics> metrics, Shutdown shutdown) {
        if (config.statsFile() == null) {
            return null;
        }
        Thread thread = new Thread(new StatsWriter(config.statsFile(), metrics, shutdown), "stats");
        thread.start();
        return thread;
    }

    static void writeFinalStats(Config config, Map<String, RouteMetrics> metrics, Shutdown shutdown) {
        if (config.statsFile() != null) {
            new StatsWriter(config.statsFile(), metrics, shutdown).write();
        }
    }

    static void joinUntil(Thread thread, long deadline) {
        long remaining = deadline - System.currentTimeMillis();
        if (remaining <= 0) {
            return;
        }
        try {
            thread.join(remaining);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
