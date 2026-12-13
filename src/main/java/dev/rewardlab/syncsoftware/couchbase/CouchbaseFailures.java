package dev.rewardlab.syncsoftware.couchbase;

import com.couchbase.client.core.error.InvalidArgumentException;
import com.couchbase.client.core.error.ValueTooLargeException;
import dev.rewardlab.syncsoftware.engine.SinkFailure;

/** Sorts Couchbase errors into temporary and permanent ones (SPEC section 8). */
final class CouchbaseFailures {

    private CouchbaseFailures() {
    }

    /** An invalid argument (for example a document id that is too long) or a value that is too large is permanent. */
    static SinkFailure translate(RuntimeException failure) {
        boolean refused = failure instanceof InvalidArgumentException || failure instanceof ValueTooLargeException;
        return refused ? SinkFailure.permanent(failure) : SinkFailure.temporary(failure);
    }
}
