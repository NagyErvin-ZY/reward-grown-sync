package dev.rewardlab.syncsoftware.ops;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** The stop request of the process. One request stops every route. */
public final class Shutdown {

    private final CountDownLatch signal = new CountDownLatch(1);

    public void request() {
        signal.countDown();
    }

    public boolean requested() {
        return signal.getCount() == 0;
    }

    /** Waits until a stop is requested. */
    public void awaitRequest() {
        while (!requested()) {
            pause(100);
        }
    }

    /** Waits for the given time, or until a stop is requested. */
    public void pause(long millis) {
        try {
            signal.await(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Waits for the given time. Throws Stopped when a stop was requested. */
    public void backoff(long millis) {
        pause(millis);
        if (requested()) {
            throw new Stopped();
        }
    }

    /** Thrown inside a route to leave it at once, when the process stops. */
    public static final class Stopped extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }
}
