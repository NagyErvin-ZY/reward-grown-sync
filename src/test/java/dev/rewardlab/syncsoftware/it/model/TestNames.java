package dev.rewardlab.syncsoftware.it.model;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Unique names for one test run. Each name starts with {@code it} and has the process id and a time-based part,
 * so copies of the tests that run at the same time never share a topic, stream, table, feed or route.
 */
public final class TestNames {

    private static final AtomicLong COUNTER = new AtomicLong();
    private static final long PROCESS = ProcessHandle.current().pid();

    private TestNames() {
    }

    /** A lowercase name that is valid for a route, a Postgres table and a NATS stream. */
    public static String lower(String purpose) {
        return "it" + purpose + unique();
    }

    /** A name with underscores, valid for a Kafka topic, a NATS stream and a Couchbase feed. */
    public static String topic(String purpose) {
        return "it_" + purpose + "_" + unique();
    }

    /** A dotted subject: each token is a valid NATS token. */
    public static String subject(String purpose) {
        return "it_" + purpose + "_" + unique() + ".events";
    }

    private static String unique() {
        long time = System.nanoTime() & 0xFFFFFFFFFFL;
        return Long.toString(PROCESS, 36) + "x" + Long.toString(time, 36) + "x" + Long.toString(COUNTER.incrementAndGet(), 36);
    }
}
