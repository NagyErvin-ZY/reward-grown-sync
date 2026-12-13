package dev.rewardlab.syncsoftware.postgres;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * The private table {@code sync_cursor}: one row for each route and lane, with the last position that the route
 * finished in that lane. A sink that writes to the same database saves the position
 * in the same transaction as its effect.
 */
final class PostgresCursors {

    /** The position that means: no event of this lane was seen yet. */
    static final long NONE = -1;

    private static final long DDL_LOCK_KEY = 7305001L;

    private PostgresCursors() {
    }

    /** Creates the table when it is missing. An advisory lock stops two processes from creating it at once. */
    static void ensureTable(Connection connection) throws SQLException {
        connection.setAutoCommit(false);
        try (Statement statement = connection.createStatement()) {
            statement.execute("select pg_advisory_xact_lock(" + DDL_LOCK_KEY + ")");
            statement.execute("create table if not exists sync_cursor (route text not null, lane text not null, "
                    + "pos bigint not null, primary key (route, lane))");
        }
        connection.commit();
    }

    static long load(Connection connection, String route, String lane) throws SQLException {
        String sql = "select pos from sync_cursor where route = ? and lane = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, route);
            statement.setString(2, lane);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : NONE;
            }
        }
    }

    /** Saves the position. A position never moves back. */
    static void save(Connection connection, String route, String lane, long position) throws SQLException {
        String sql = "insert into sync_cursor (route, lane, pos) values (?, ?, ?) "
                + "on conflict (route, lane) do update set pos = greatest(sync_cursor.pos, excluded.pos)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, route);
            statement.setString(2, lane);
            statement.setLong(3, position);
            statement.executeUpdate();
        }
    }
}
