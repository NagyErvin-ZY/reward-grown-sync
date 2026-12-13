package dev.rewardlab.syncsoftware.postgres;

import dev.rewardlab.syncsoftware.engine.Sink;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.spec.Connections;
import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Outcome;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** Appends each event as a row. The unique id makes a repeated event a no-op. */
public final class PostgresAppendSink implements Sink {

    private final PostgresSession session;
    private final String sql;

    public PostgresAppendSink(Connections.Postgres settings, String table) {
        this.session = new PostgresSession(settings, true);
        this.sql = "insert into " + PostgresSession.quoted(table)
                + " (id, key, body) values (?, ?, ?) on conflict (id) do nothing";
    }

    @Override
    public Outcome write(Event event) throws SinkFailure {
        try {
            return insert(event);
        } catch (SQLException failure) {
            session.reset();
            throw PostgresFailures.translate(failure);
        }
    }

    @Override
    public void close() {
        session.reset();
    }

    private Outcome insert(Event event) throws SQLException {
        try (PreparedStatement statement = session.connection().prepareStatement(sql)) {
            statement.setString(1, event.id());
            statement.setString(2, event.key());
            statement.setString(3, event.body().toString());
            return statement.executeUpdate() == 1 ? Outcome.STORED : Outcome.PRESENT;
        }
    }
}
