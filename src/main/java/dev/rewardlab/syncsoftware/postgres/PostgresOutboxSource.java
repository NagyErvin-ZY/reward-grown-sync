package dev.rewardlab.syncsoftware.postgres;

import dev.rewardlab.syncsoftware.engine.Source;
import dev.rewardlab.syncsoftware.spec.Connections;
import dev.rewardlab.syncsoftware.engine.Incoming;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads an outbox table in the order of {@code seq}. Another transaction can make a smaller seq visible later,
 * so a gap waits while a transaction is in flight. A gap is dead when no transaction is in flight and every
 * value of the gap was allocated: a rolled-back seq then never blocks the lane.
 */
public final class PostgresOutboxSource implements Source {

    /** The lane of an outbox table. */
    static final String LANE = "outbox";

    private static final int BATCH = 200;

    private final PostgresSession session;
    private final String route;
    private final String table;
    private final String readSql;
    private long cursor = PostgresCursors.NONE;

    public PostgresOutboxSource(Connections.Postgres settings, String route, String table) {
        this(new PostgresSession(settings, true), route, table);
    }

    PostgresOutboxSource(PostgresSession session, String route, String table) {
        this.session = session;
        this.route = route;
        this.table = table;
        this.readSql = "select seq, id, key, body from " + PostgresSession.quoted(table)
                + " where seq > ? order by seq limit " + BATCH;
    }

    @Override
    public List<Incoming> poll() throws SQLException {
        try {
            return readReady(session.connection());
        } catch (SQLException failure) {
            session.reset();
            throw failure;
        }
    }

    @Override
    public void commit(Incoming incoming) throws SQLException {
        try {
            PostgresCursors.save(session.connection(), route, LANE, incoming.position());
            cursor = incoming.position();
        } catch (SQLException failure) {
            session.reset();
            throw failure;
        }
    }

    @Override
    public void close() {
        session.reset();
    }

    private List<Incoming> readReady(Connection connection) throws SQLException {
        if (cursor == PostgresCursors.NONE) {
            cursor = Math.max(0, PostgresCursors.load(connection, route, LANE));
        }
        long allocated = lastAllocatedSeq(connection);
        boolean nothingInFlight = transactionsInFlight(connection) == 0;
        List<Incoming> ready = new ArrayList<>();
        long expected = cursor + 1;
        try (PreparedStatement statement = connection.prepareStatement(readSql);
             ResultSet rows = queryAfterCursor(statement)) {
            while (rows.next()) {
                long seq = rows.getLong("seq");
                if (seq > expected && !(nothingInFlight && seq - 1 <= allocated)) {
                    break;
                }
                ready.add(new Incoming(rows.getString("id"), rows.getString("key"), rows.getString("body"),
                        LANE, seq, true));
                expected = seq + 1;
            }
        }
        return ready;
    }

    /** Binds the cursor to the read and runs it. */
    private ResultSet queryAfterCursor(PreparedStatement statement) throws SQLException {
        statement.setLong(1, cursor);
        return statement.executeQuery();
    }

    /** The highest value that the sequence gave out, whether its transaction committed or not. */
    private long lastAllocatedSeq(Connection connection) throws SQLException {
        String sql = "select coalesce(pg_sequence_last_value(pg_get_serial_sequence(?, 'seq')::regclass), 0)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, PostgresSession.quoted(table));
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    private static long transactionsInFlight(Connection connection) throws SQLException {
        String sql = "select count(*) from pg_snapshot_xip(pg_current_snapshot())";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getLong(1);
        }
    }
}
