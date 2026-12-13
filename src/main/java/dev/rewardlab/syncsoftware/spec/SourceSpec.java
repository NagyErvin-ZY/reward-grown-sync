package dev.rewardlab.syncsoftware.spec;

/**
 * A source of a route (the {@code from} key).
 *
 * @param system the system of the source
 * @param name the topic, the subject, the table or the feed
 * @param stream the NATS stream; null for the other systems
 * @param ackWaitMs the NATS acknowledgement wait; 0 for the other systems
 */
public record SourceSpec(SystemKind system, String name, String stream, long ackWaitMs) {
}
