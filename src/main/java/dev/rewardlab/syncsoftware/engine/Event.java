package dev.rewardlab.syncsoftware.engine;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * An event that is ready for a sink (SPEC section 4, step 5).
 *
 * @param id the id; it never changes
 * @param key the key for the sink
 * @param body the body for the sink
 * @param lane the lane of the source
 * @param position the position of the source in the lane
 * @param delta the value that an apply sink adds to the sum; 0 when the route has no sum
 */
public record Event(String id, String key, ObjectNode body, String lane, long position, long delta) {
}
