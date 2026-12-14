package dev.rewardlab.syncsoftware.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.rewardlab.syncsoftware.spec.Connections;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;

class PostgresSessionTest {

    private static final String URL = "jdbc:postgresql://127.0.0.1:1/sync";
    private static final Connections.Postgres SETTINGS = new Connections.Postgres(URL, "sync", "secret");

    private final Connection connection = mock(Connection.class);
    private final Statement statement = mock(Statement.class);

    /** Makes DriverManager hand out the connection mock. The handle must be closed to restore the real method. */
    private MockedStatic<DriverManager> driverReturns(Connection handed) {
        MockedStatic<DriverManager> drivers = mockStatic(DriverManager.class);
        drivers.when(() -> DriverManager.getConnection(anyString(), any(Properties.class))).thenReturn(handed);
        return drivers;
    }

    @Test
    void theConnectionIsOpenedWithTheConfiguredUserPasswordAndTimeouts() throws Exception {
        ArgumentCaptor<Properties> properties = ArgumentCaptor.forClass(Properties.class);
        when(connection.createStatement()).thenReturn(statement);

        try (MockedStatic<DriverManager> drivers = driverReturns(connection)) {
            new PostgresSession(SETTINGS, true).connection();

            drivers.verify(() -> DriverManager.getConnection(eq(URL), properties.capture()));
        }

        assertThat(properties.getValue().getProperty("user")).isEqualTo("sync");
        assertThat(properties.getValue().getProperty("password")).isEqualTo("secret");
        assertThat(properties.getValue().getProperty("connectTimeout")).isEqualTo("5");
        assertThat(properties.getValue().getProperty("socketTimeout")).isEqualTo("20");
    }

    @Test
    void theConnectionIsOpenedOnceAndTheSameOneIsReturnedToLaterCalls() throws Exception {
        when(connection.createStatement()).thenReturn(statement);

        try (MockedStatic<DriverManager> drivers = driverReturns(connection)) {
            PostgresSession session = new PostgresSession(SETTINGS, true);

            assertThat(session.connection()).isSameAs(connection);
            assertThat(session.connection()).isSameAs(connection);

            drivers.verify(() -> DriverManager.getConnection(anyString(), any(Properties.class)), times(1));
        }
    }

    @Test
    void openingTheConnectionCreatesTheCursorTableBeforeTheAutoCommitIsSet() throws Exception {
        when(connection.createStatement()).thenReturn(statement);

        try (MockedStatic<DriverManager> drivers = driverReturns(connection)) {
            new PostgresSession(SETTINGS, true).connection();
        }

        verify(statement).execute(contains("create table if not exists sync_cursor"));
        verify(statement).execute(contains("pg_advisory_xact_lock"));
        InOrder order = inOrder(connection);
        order.verify(connection).setAutoCommit(false);
        order.verify(connection).commit();
        order.verify(connection).setAutoCommit(true);
    }

    @Test
    void aSessionWithoutAutoCommitLeavesTheConnectionInATransactionMode() throws Exception {
        when(connection.createStatement()).thenReturn(statement);

        try (MockedStatic<DriverManager> drivers = driverReturns(connection)) {
            new PostgresSession(SETTINGS, false).connection();
        }

        InOrder order = inOrder(connection);
        order.verify(connection).commit();
        order.verify(connection).setAutoCommit(false);
    }

    @Test
    void aFailureWhileSettingUpTheConnectionClosesItAndRethrowsTheFailure() throws Exception {
        when(connection.createStatement()).thenThrow(new SQLException("no table rights"));

        try (MockedStatic<DriverManager> drivers = driverReturns(connection)) {
            PostgresSession session = new PostgresSession(SETTINGS, true);

            assertThatThrownBy(session::connection)
                    .isInstanceOf(SQLException.class)
                    .hasMessage("no table rights");
        }

        verify(connection).close();
    }

    @Test
    void resetClosesTheConnectionAndTheNextCallOpensANewOne() throws Exception {
        when(connection.createStatement()).thenReturn(statement);

        try (MockedStatic<DriverManager> drivers = driverReturns(connection)) {
            PostgresSession session = new PostgresSession(SETTINGS, true);
            session.connection();

            session.reset();
            assertThat(session.connection()).isSameAs(connection);

            drivers.verify(() -> DriverManager.getConnection(anyString(), any(Properties.class)), times(2));
        }

        verify(connection).close();
    }

    @Test
    void resetOfASessionThatNeverConnectedDoesNothing() {
        assertThatCode(() -> new PostgresSession(SETTINGS, true).reset()).doesNotThrowAnyException();
    }
}
