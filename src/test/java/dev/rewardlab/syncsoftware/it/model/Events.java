package dev.rewardlab.syncsoftware.it.model;

import java.util.List;

/**
 * The events that every matrix test writes, and the content that each sink must hold after delivery.
 * The route keeps only events with type order. Keys are customers.
 */
public final class Events {

    private static final String FIRST = "{\"amount\":5,\"customer\":\"c1\",\"type\":\"order\"}";
    private static final String FILTERED = "{\"amount\":7,\"customer\":\"c1\",\"type\":\"other\"}";
    private static final String THIRD = "{\"amount\":9,\"customer\":\"c2\",\"type\":\"order\"}";
    private static final String FOURTH = "{\"amount\":11,\"customer\":\"c1\",\"type\":\"order\"}";

    /** The events in source order. The second one is filtered out. */
    public static final List<Row> ALL = List.of(
            new Row("a1", "c1", FIRST),
            new Row("a2", "c1", FILTERED),
            new Row("a3", "c2", THIRD),
            new Row("a4", "c1", FOURTH));

    private Events() {
    }

    /** The lines of an append sink after delivery: every event that passes the filter, in source order. */
    public static List<String> appendLines() {
        return List.of(
                Canonical.appendLine("a1", "c1", FIRST),
                Canonical.appendLine("a3", "c2", THIRD),
                Canonical.appendLine("a4", "c1", FOURTH));
    }

    /** The lines of an apply sink after delivery: one state for each key, sorted by key. */
    public static List<String> applyLines() {
        return List.of(
                Canonical.applyLine("c1", 2, 16, Canonical.body(FOURTH)),
                Canonical.applyLine("c2", 1, 9, Canonical.body(THIRD)));
    }
}
