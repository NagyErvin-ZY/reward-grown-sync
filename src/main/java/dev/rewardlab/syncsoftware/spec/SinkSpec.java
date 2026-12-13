package dev.rewardlab.syncsoftware.spec;

import dev.rewardlab.syncsoftware.json.PathExpr;

/**
 * A sink of a route (the {@code to} or {@code dlq} key).
 *
 * @param system the system of the sink
 * @param name the topic, the subject, the table, the feed or the prefix
 * @param apply true for mode {@code apply}, false for an append sink
 * @param sum the path of the sum, or null when there is none
 */
public record SinkSpec(SystemKind system, String name, boolean apply, PathExpr sum) {
}
