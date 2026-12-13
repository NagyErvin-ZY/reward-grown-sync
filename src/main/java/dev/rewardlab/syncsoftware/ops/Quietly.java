package dev.rewardlab.syncsoftware.ops;

/** Runs a close or a cleanup step whose failure does not change the outcome. */
public final class Quietly {

    private Quietly() {
    }

    /** One step that may fail. */
    @FunctionalInterface
    public interface Action {
        void run() throws Exception;
    }

    public static void attempt(Action action) {
        try {
            action.run();
        } catch (Exception ignored) {
            // reward:expected the caller already has the failure that matters, so a broken close is ignored
        }
    }
}
