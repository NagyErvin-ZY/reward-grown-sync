package dev.rewardlab.syncsoftware.nats;

import dev.rewardlab.syncsoftware.engine.SinkFailure;
import io.nats.client.JetStreamApiException;

/** Sorts NATS errors into temporary and permanent ones (SPEC section 8). */
final class NatsFailures {

    /** The server refuses a message that is larger than the stream allows. */
    private static final int MESSAGE_TOO_LARGE = 10054;

    private NatsFailures() {
    }

    /**
     * A message that is too large, or an argument that the client refuses, is permanent.
     * Other failures are temporary.
     */
    static SinkFailure translate(Exception failure) {
        boolean tooLarge = failure instanceof JetStreamApiException apiFailure
                && apiFailure.getApiErrorCode() == MESSAGE_TOO_LARGE;
        boolean refused = failure instanceof IllegalArgumentException || tooLarge;
        return refused ? SinkFailure.permanent(failure) : SinkFailure.temporary(failure);
    }
}
