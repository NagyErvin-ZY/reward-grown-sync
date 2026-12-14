package dev.rewardlab.syncsoftware.pipeline;

import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.engine.Sink;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.ops.RouteMetrics;
import dev.rewardlab.syncsoftware.ops.Shutdown;
import dev.rewardlab.syncsoftware.spec.RouteSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Handles one item from the source: transform, write with retries, and dead letter when the SPEC says so. */
public final class EventProcessor {

    private static final Logger LOG = LoggerFactory.getLogger(EventProcessor.class);

    private final RouteSpec spec;
    private final Transform transform;
    private final Sink sink;
    private final Sink deadLetterSink;
    private final RouteMetrics metrics;
    private final Shutdown shutdown;

    public EventProcessor(RouteSpec spec, Destinations destinations, RouteMetrics metrics, Shutdown shutdown) {
        this.spec = spec;
        this.transform = new Transform(spec);
        this.sink = destinations.sink();
        this.deadLetterSink = destinations.deadLetterSink();
        this.metrics = metrics;
        this.shutdown = shutdown;
    }

    /** Processes one item to its end: filtered, in the sink, or in the DLQ. */
    public void process(Incoming incoming) {
        Step step = transform.apply(incoming);
        if (step.isFiltered()) {
            metrics.filtered();
        } else if (step.isFailed()) {
            deadLetter(step.error(), step.key(), incoming, null);
        } else {
            deliver(step.event(), incoming);
        }
    }

    private void deliver(Event event, Incoming incoming) {
        try {
            Outcome outcome = write(sink, event);
            if (outcome == Outcome.VALUE_REJECTED) {
                deadLetter("value", event.key(), incoming, null);
            } else {
                metrics.delivered();
            }
        } catch (SinkFailure failure) {
            deadLetter("sink", event.key(), incoming, failure);
        }
    }

    /**
     * Writes with the retry rules of SPEC section 8. A temporary failure is retried without a limit.
     * A permanent one is thrown when its attempts are used up.
     */
    private Outcome write(Sink target, Event event) throws SinkFailure {
        int failedAttempts = 0;
        while (true) {
            SinkFailure failure;
            try {
                return target.write(event);
            } catch (SinkFailure caught) {
                failure = caught;
            }
            failedAttempts++;
            metrics.retry();
            LOG.warn("route {}: attempt {} to write event {} failed",
                    spec.name(), failedAttempts, event.id(), failure);
            if (!failure.temporary() && failedAttempts >= spec.retry().maxAttempts()) {
                throw failure;
            }
            shutdown.backoff(spec.retry().delayAfter(failedAttempts));
        }
    }

    private void deadLetter(String error, String key, Incoming incoming, Throwable cause) {
        metrics.deadLettered();
        Event dead = DeadLetter.of(spec.name(), incoming, error, key);
        if (deadLetterSink == null) {
            LOG.error("route {}: event {} dropped with error {}", spec.name(), incoming.id(), error, cause);
            return;
        }
        try {
            write(deadLetterSink, dead);
        } catch (SinkFailure failure) {
            metrics.lost();
            LOG.error("route {}: dead letter {} could not be written", spec.name(), dead.id(), failure);
        }
    }
}
