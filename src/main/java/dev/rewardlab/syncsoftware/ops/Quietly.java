package dev.rewardlab.syncsoftware.ops;

/** Runs a close or a cleanup step whose failure does not change the outcome. */
public final class Quietly {

    private Quietly() {
    }

    /** Runs one step that may fail. A close method has this shape, so it is passed as it is. */
    public static void attempt(AutoCloseable step) {
        try {
            step.close();
        } catch (Exception ignored) {
            // reward:expected the caller already has the failure that matters, so a broken close is ignored
        }
    }
}
