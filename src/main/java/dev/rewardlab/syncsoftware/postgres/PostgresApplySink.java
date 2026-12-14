package dev.rewardlab.syncsoftware.postgres;

import dev.rewardlab.syncsoftware.engine.Sink;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.spec.Connections;
import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.json.Sums;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Keeps one state row for each key. The state and the lane position change in one transaction, so an event
 * changes the state exactly once, also after a crash.
 */
public final class PostgresApplySink implements Sink {

    private final PostgresSession session;
    private final String route;
    private final String table;

    public PostgresApplySink(Connections.Postgres settings, String route, String table) {
        this(new PostgresSession(settings, false), route, table);
    }

    /** Uses the given session. The unit tests pass a session that returns a fake connection. */
    PostgresApplySink(PostgresSession session, String route, String table) {
        this.session = session;
        this.route = route;
        this.table = PostgresSession.quoted(table);
    }

    @Override
    public Outcome write(Event event) throws SinkFailure {
        try {
            return applyInTransaction(event);
        } catch (SQLException failure) {
            session.reset();
            throw PostgresFailures.translate(failure);
        }
    }

    @Override
    public void close() {
        session.reset();
    }

    private Outcome applyInTransaction(Event event) throws SQLException {
        Connection connection = session.connection();
        if (PostgresCursors.load(connection, route, event.lane()) >= event.position()) {
            connection.commit();
            return Outcome.PRESENT;
        }
        Outcome outcome = applyState(connection, event);
        if (outcome == Outcome.VALUE_REJECTED) {
            connection.rollback();
            return outcome;
        }
        PostgresCursors.save(connection, route, event.lane(), event.position());
        connection.commit();
        return outcome;
    }

    private Outcome applyState(Connection connection, Event event) throws SQLException {
        insertRowIfMissing(connection, event);
        try (PreparedStatement select = connection.prepareStatement(
                "select count, sum from " + table + " where key = ? for update")) {
            select.setString(1, event.key());
            try (ResultSet row = select.executeQuery()) {
                row.next();
                if (!Sums.fits(row.getLong("sum"), event.delta())) {
                    return Outcome.VALUE_REJECTED;
                }
                updateRow(connection, event, row.getLong("count"), row.getLong("sum"));
                return Outcome.STORED;
            }
        }
    }

    private void insertRowIfMissing(Connection connection, Event event) throws SQLException {
        String sql = "insert into " + table + " (key, last, count, sum) values (?, ?, 0, 0)"
                + " on conflict (key) do nothing";
        try (PreparedStatement insert = connection.prepareStatement(sql)) {
            insert.setString(1, event.key());
            insert.setString(2, event.body().toString());
            insert.executeUpdate();
        }
    }

    private void updateRow(Connection connection, Event event, long count, long sum) throws SQLException {
        String sql = "update " + table + " set last = ?, count = ?, sum = ? where key = ?";
        try (PreparedStatement update = connection.prepareStatement(sql)) {
            update.setString(1, event.body().toString());
            update.setLong(2, count + 1);
            update.setLong(3, sum + event.delta());
            update.setString(4, event.key());
            update.executeUpdate();
        }
    }
}
