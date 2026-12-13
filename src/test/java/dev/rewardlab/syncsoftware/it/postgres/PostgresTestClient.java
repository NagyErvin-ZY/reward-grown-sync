package dev.rewardlab.syncsoftware.it.postgres;

import dev.rewardlab.syncsoftware.it.model.Row;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** Creates tables and reads rows of the real Postgres server. */
public final class PostgresTestClient {

    static final String URL = "jdbc:postgresql://127.0.0.1:55432/sync";

    private PostgresTestClient() {
    }

    /** One state row of an apply table. */
    public record State(String key, String last, long count, long sum) {
    }

    /** Creates a table in the form of the outbox and of the append sink (SPEC section 5). */
    public static void createOutbox(String table) throws SQLException {
        execute("create table " + table + " (seq bigint generated always as identity primary key, "
                + "id text not null unique, key text not null, body text not null)");
    }

    /** Creates an apply table (SPEC section 6). */
    public static void createApply(String table) throws SQLException {
        execute("create table " + table + " (key text primary key, last text not null, "
                + "count bigint not null, sum bigint not null)");
    }

    public static void drop(String table) throws SQLException {
        execute("drop table if exists " + table);
    }

    /** Inserts one row in its own transaction. */
    public static void insert(String table, Row row) throws SQLException {
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(
                     "insert into " + table + " (id, key, body) values (?, ?, ?)")) {
            statement.setString(1, row.id());
            statement.setString(2, row.key());
            statement.setString(3, row.body());
            statement.executeUpdate();
        }
    }

    /** The rows of an outbox or append table, in seq order. */
    public static List<Row> rows(String table) throws SQLException {
        List<Row> rows = new ArrayList<>();
        try (Connection connection = connect();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("select id, key, body from " + table + " order by seq")) {
            while (result.next()) {
                rows.add(new Row(result.getString(1), result.getString(2), result.getString(3)));
            }
        }
        return rows;
    }

    /** The states of an apply table, ordered by key. */
    public static List<State> states(String table) throws SQLException {
        List<State> states = new ArrayList<>();
        try (Connection connection = connect();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(
                     "select key, last, count, sum from " + table + " order by key")) {
            while (result.next()) {
                states.add(new State(result.getString(1), result.getString(2), result.getLong(3), result.getLong(4)));
            }
        }
        return states;
    }

    /** Removes the cursor rows that the program wrote for a route (SPEC section 10). Does nothing before the table exists. */
    public static void deleteCursors(String route) throws SQLException {
        try (Connection connection = connect();
             Statement exists = connection.createStatement();
             ResultSet result = exists.executeQuery("select to_regclass('sync_cursor') is not null")) {
            result.next();
            if (!result.getBoolean(1)) {
                return;
            }
            try (PreparedStatement statement = connection.prepareStatement("delete from sync_cursor where route = ?")) {
                statement.setString(1, route);
                statement.executeUpdate();
            }
        }
    }

    private static void execute(String sql) throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(URL, "sync", "sync");
    }
}
