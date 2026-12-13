package dev.rewardlab.syncsoftware.pipeline;

import dev.rewardlab.syncsoftware.engine.EndpointFactory;
import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.engine.Sink;
import dev.rewardlab.syncsoftware.engine.Source;
import dev.rewardlab.syncsoftware.ops.RouteMetrics;
import dev.rewardlab.syncsoftware.ops.Shutdown;
import dev.rewardlab.syncsoftware.spec.RouteSpec;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Runs one route in its own thread until the process stops. A route that is blocked does not stop the others. */
public final class RouteRunner implements Runnable {

    private static final Logger LOG = LoggerFactory.getLogger(RouteRunner.class);
    private static final long IDLE_PAUSE_MS = 50;

    private final RouteSpec spec;
    private final EndpointFactory endpoints;
    private final Shutdown shutdown;
    private final RouteMetrics metrics;

    public RouteRunner(RouteSpec spec, EndpointFactory endpoints, Shutdown shutdown, RouteMetrics metrics) {
        this.spec = spec;
        this.endpoints = endpoints;
        this.shutdown = shutdown;
        this.metrics = metrics;
    }

    @Override
    public void run() {
        try (Source source = endpoints.source(spec);
             Sink sink = endpoints.sink(spec.to(), spec.name());
             Sink deadLetters = spec.dlq() == null ? null : endpoints.sink(spec.dlq(), spec.name())) {
            EventProcessor processor = new EventProcessor(spec, new Destinations(sink, deadLetters), metrics, shutdown);
            pump(source, processor);
        } catch (Shutdown.Stopped stopped) {
            metrics.stopped();
            LOG.warn("route {} stopped on request", spec.name(), stopped);
        }
    }

    private void pump(Source source, EventProcessor processor) {
        while (!shutdown.requested()) {
            List<Incoming> batch = poll(source);
            if (batch.isEmpty()) {
                shutdown.pause(IDLE_PAUSE_MS);
            }
            for (Incoming incoming : batch) {
                processor.process(incoming);
                commit(source, incoming);
            }
        }
    }

    private List<Incoming> poll(Source source) {
        try {
            return source.poll();
        } catch (Exception failure) {
            metrics.retry();
            LOG.warn("route {}: the source could not be read", spec.name(), failure);
            shutdown.pause(spec.retry().backoffMs());
            return List.of();
        }
    }

    private void commit(Source source, Incoming incoming) {
        try {
            source.commit(incoming);
        } catch (Exception failure) {
            metrics.retry();
            LOG.warn("route {}: position {} could not be committed", spec.name(), incoming.position(), failure);
        }
    }
}
