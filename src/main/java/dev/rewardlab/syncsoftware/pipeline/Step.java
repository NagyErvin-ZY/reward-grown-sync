package dev.rewardlab.syncsoftware.pipeline;

import dev.rewardlab.syncsoftware.engine.Event;

/**
 * The result of the steps for one item: an event for the sink, a filter, or a failure.
 *
 * @param event the event, or null
 * @param error the DLQ error name ({@code parse}, {@code key} or {@code value}), or null
 * @param key the key of the event at the time of the error
 */
public record Step(Event event, String error, String key) {

    public static Step ready(Event event) {
        return new Step(event, null, event.key());
    }

    public static Step filtered() {
        return new Step(null, null, null);
    }

    public static Step failed(String error, String key) {
        return new Step(null, error, key);
    }

    public boolean isFiltered() {
        return event == null && error == null;
    }

    public boolean isFailed() {
        return error != null;
    }
}
