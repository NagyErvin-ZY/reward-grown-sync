package dev.rewardlab.syncsoftware.postgres;

import dev.rewardlab.syncsoftware.ops.Quietly;
import dev.rewardlab.syncsoftware.spec.Connections;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/** One JDBC connection, opened on first use. After a failure the caller resets it, and the next use opens a new one. */
public final class PostgresSession {

    private static final String CONNECT_TIMEOUT_S = "5";
    private static final String SOCKET_TIMEOUT_S = "20";

    private final Connections.Postgres settings;
    private final boolean autoCommit;
    private Connection connection;

    public PostgresSession(Connections.Postgres settings, boolean autoCommit) {
        this.settings = settings;
        this.autoCommit = autoCommit;
    }

    /** The open connection. Opens it, and creates the private cursor table, when there is none. */
    public Connection connection() throws SQLException {
        if (connection == null) {
            connection = open();
        }
        return connection;
    }

    /** Closes the connection. The next call to connection() opens a new one. */
    public void reset() {
        Connection closing = connection;
        connection = null;
        Quietly.attempt(() -> {
            if (closing != null) {
                closing.close();
            }
        });
    }

    /** Quotes an identifier that the config file has checked. */
    public static String quoted(String identifier) {
        return "\"" + identifier + "\"";
    }

    private Connection open() throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("user", settings.user());
        properties.setProperty("password", settings.password());
        properties.setProperty("connectTimeout", CONNECT_TIMEOUT_S);
        properties.setProperty("socketTimeout", SOCKET_TIMEOUT_S);
        Connection opened = DriverManager.getConnection(settings.url(), properties);
        try {
            PostgresCursors.ensureTable(opened);
            opened.setAutoCommit(autoCommit);
            return opened;
        } catch (SQLException failure) {
            Quietly.attempt(opened::close);
            throw failure;
        }
    }
}
