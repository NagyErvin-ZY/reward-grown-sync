package dev.rewardlab.syncsoftware.pipeline;

import dev.rewardlab.syncsoftware.engine.Sink;

/**
 * The sinks of a route.
 *
 * @param sink the sink of the route
 * @param deadLetterSink the DLQ sink, or null when the route has no DLQ
 */
public record Destinations(Sink sink, Sink deadLetterSink) {
}
