package dev.rewardlab.syncsoftware.it;

import java.time.Duration;

/** Polls a condition until it holds, or fails when the limit has passed. */
final class Waiting {

    private static final long POLL_MS = 200;

    private Waiting() {
    }

    /** A condition that reads the servers, so it can fail. */
    @FunctionalInterface
    interface Check {
        boolean holds() throws Exception;
    }

    static void until(String what, Check check, Duration limit) throws Exception {
        long deadline = System.nanoTime() + limit.toNanos();
        while (!check.holds()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out waiting for " + what);
            }
            Thread.sleep(POLL_MS);
        }
    }
}
