package dev.rewardlab.syncsoftware.engine;

/**
 * A sink write that failed. A temporary failure is retried forever.
 * A permanent one goes to the DLQ after the attempts.
 */
public final class SinkFailure extends Exception {

    private static final long serialVersionUID = 1L;

    private final boolean temporaryFailure;

    private SinkFailure(boolean temporaryFailure, Throwable cause) {
        super(cause == null ? "no cause" : cause.toString(), cause);
        this.temporaryFailure = temporaryFailure;
    }

    public static SinkFailure temporary(Throwable cause) {
        return new SinkFailure(true, cause);
    }

    public static SinkFailure permanent(Throwable cause) {
        return new SinkFailure(false, cause);
    }

    public boolean temporary() {
        return temporaryFailure;
    }
}
