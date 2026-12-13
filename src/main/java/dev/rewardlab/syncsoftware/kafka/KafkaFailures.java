package dev.rewardlab.syncsoftware.kafka;

import dev.rewardlab.syncsoftware.engine.SinkFailure;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.common.errors.ApiException;
import org.apache.kafka.common.errors.RetriableException;

/** Sorts Kafka errors into temporary and permanent ones (SPEC section 8). */
final class KafkaFailures {

    private KafkaFailures() {
    }

    /**
     * A retriable error is temporary. Any other broker error refuses this record, so it is permanent.
     * The cause of an {@link ExecutionException} is the error that is sorted.
     */
    static SinkFailure translate(Exception failure) {
        Throwable cause = failure instanceof ExecutionException && failure.getCause() != null
                ? failure.getCause() : failure;
        boolean permanent = cause instanceof ApiException && !(cause instanceof RetriableException);
        return permanent ? SinkFailure.permanent(cause) : SinkFailure.temporary(cause);
    }
}
