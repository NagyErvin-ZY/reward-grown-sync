package dev.rewardlab.syncsoftware.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.json.Json;
import dev.rewardlab.syncsoftware.spec.Connections;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class PostgresAppendSinkTest {

    private static final Connections.Postgres SETTINGS =
            new Connections.Postgres("jdbc:postgresql://127.0.0.1:1/sync", "sync", "secret");

    private final Connection connection = mock(Connection.class);
    private final Statement setup = mock(Statement.class);
    private final PreparedStatement insert = mock(PreparedStatement.class);

    /** Makes DriverManager hand out the connection mock. The handle must be closed to restore the real method. */
    private MockedStatic<DriverManager> driverReturnsConnection() throws SQLException {
        when(connection.createStatement()).thenReturn(setup);
        when(connection.prepareStatement(startsWith("insert into \"events\""))).thenReturn(insert);
        MockedStatic<DriverManager> drivers = mockStatic(DriverManager.class);
        drivers.when(() -> DriverManager.getConnection(anyString(), any(Properties.class))).thenReturn(connection);
        return drivers;
    }

    private static Event event() throws Exception {
        return new Event("a1", "k1", Json.parseObject("{\"type\":\"order\"}"), "p0", 7, 0);
    }

    @Test
    void aNewEventIsInsertedWithItsIdKeyAndBodyAndIsStored() throws Exception {
        when(insert.executeUpdate()).thenReturn(1);

        try (MockedStatic<DriverManager> drivers = driverReturnsConnection()) {
            Outcome outcome = new PostgresAppendSink(SETTINGS, "events").write(event());

            assertThat(outcome).isEqualTo(Outcome.STORED);
        }

        verify(insert).setString(1, "a1");
        verify(insert).setString(2, "k1");
        verify(insert).setString(3, "{\"type\":\"order\"}");
    }

    @Test
    void aRowWithARepeatedIdIsSkippedByTheInsertAndReportedAsPresent() throws Exception {
        when(insert.executeUpdate()).thenReturn(0);

        try (MockedStatic<DriverManager> drivers = driverReturnsConnection()) {
            assertThat(new PostgresAppendSink(SETTINGS, "events").write(event())).isEqualTo(Outcome.PRESENT);
        }

        verify(connection).prepareStatement(contains("on conflict (id) do nothing"));
    }

    @Test
    void aFailedInsertResetsTheConnectionAndTheNextWriteOpensANewOne() throws Exception {
        when(insert.executeUpdate()).thenThrow(new SQLException("connection reset")).thenReturn(1);

        try (MockedStatic<DriverManager> drivers = driverReturnsConnection()) {
            PostgresAppendSink sink = new PostgresAppendSink(SETTINGS, "events");

            assertThatThrownBy(() -> sink.write(event())).isInstanceOf(SinkFailure.class);
            assertThat(sink.write(event())).isEqualTo(Outcome.STORED);

            drivers.verify(() -> DriverManager.getConnection(anyString(), any(Properties.class)), times(2));
        }

        verify(connection).close();
    }

    @Test
    void closingTheSinkClosesItsOpenConnection() throws Exception {
        when(insert.executeUpdate()).thenReturn(1);

        try (MockedStatic<DriverManager> drivers = driverReturnsConnection()) {
            PostgresAppendSink sink = new PostgresAppendSink(SETTINGS, "events");
            sink.write(event());

            sink.close();
        }

        verify(connection).close();
    }
}
