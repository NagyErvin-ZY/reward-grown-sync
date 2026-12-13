package dev.rewardlab.syncsoftware.engine;

/**
 * One item that a source delivers, before the route has read its body (SPEC section 5).
 *
 * @param id the id of the event
 * @param key the key of the event
 * @param payload the payload as text; the body of the event
 * @param lane the lane: the sequence of the events in one lane is kept
 * @param position the position in the lane; it grows in one lane
 * @param usable false when the source found that the item is not a usable event (error {@code parse})
 */
public record Incoming(String id, String key, String payload, String lane, long position, boolean usable) {
}
