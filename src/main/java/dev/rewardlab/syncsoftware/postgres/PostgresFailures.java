package dev.rewardlab.syncsoftware.postgres;

import dev.rewardlab.syncsoftware.engine.SinkFailure;
import java.sql.SQLException;

/** Sorts Postgres errors into temporary and permanent ones (SPEC section 8). */
final class PostgresFailures {

    private PostgresFailures() {
    }

    /** Errors on data (class 22) and on constraints (class 23) refuse the event. Other errors are temporary. */
    static SinkFailure translate(SQLException failure) {
        String state = failure.getSQLState();
        boolean refused = state != null && (state.startsWith("22") || state.startsWith("23"));
        return refused ? SinkFailure.permanent(failure) : SinkFailure.temporary(failure);
    }
}
