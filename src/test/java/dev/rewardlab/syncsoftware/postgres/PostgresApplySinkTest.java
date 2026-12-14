package dev.rewardlab.syncsoftware.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.json.Json;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;

class PostgresApplySinkTest {

    private static final String READ_POSITION = "select pos from sync_cursor";
    private static final String SAVE_POSITION = "insert into sync_cursor";
    private static final String INSERT_STATE = "insert into \"order_state\" (key, last, count, sum)";
    private static final String READ_STATE = "select count, sum from \"order_state\"";
    private static final String UPDATE_STATE = "update \"order_state\"";

    private final PostgresSession session = mock(PostgresSession.class);
    private final Connection connection = mock(Connection.class);
    private final PreparedStatement readPosition = mock(PreparedStatement.class);
    private final PreparedStatement savePosition = mock(PreparedStatement.class);
    private final PreparedStatement insertState = mock(PreparedStatement.class);
    private final PreparedStatement readState = mock(PreparedStatement.class);
    private final PreparedStatement updateState = mock(PreparedStatement.class);
    private final ResultSet positionRows = mock(ResultSet.class);
    private final ResultSet stateRows = mock(ResultSet.class);

    /** A sink whose connection answers each statement of the apply protocol with a mock. */
    private PostgresApplySink sink() throws SQLException {
        when(session.connection()).thenReturn(connection);
        when(connection.prepareStatement(startsWith(READ_POSITION))).thenReturn(readPosition);
        when(connection.prepareStatement(startsWith(SAVE_POSITION))).thenReturn(savePosition);
        when(connection.prepareStatement(startsWith(INSERT_STATE))).thenReturn(insertState);
        when(connection.prepareStatement(startsWith(READ_STATE))).thenReturn(readState);
        when(connection.prepareStatement(startsWith(UPDATE_STATE))).thenReturn(updateState);
        when(readPosition.executeQuery()).thenReturn(positionRows);
        when(readState.executeQuery()).thenReturn(stateRows);
        return new PostgresApplySink(session, "r", "order_state");
    }

    /** The event at position 7 of lane p0, for key k1, with the given delta for the sum. */
    private static Event event(long delta) throws Exception {
        return new Event("a1", "k1", Json.parseObject("{\"type\":\"order\"}"), "p0", 7, delta);
    }

    private void lanePositionIs(long position) throws SQLException {
        when(positionRows.next()).thenReturn(true);
        when(positionRows.getLong(1)).thenReturn(position);
    }

    private void laneHasNoPosition() throws SQLException {
        when(positionRows.next()).thenReturn(false);
    }

    private void stateIs(long count, long sum) throws SQLException {
        when(stateRows.next()).thenReturn(true);
        when(stateRows.getLong("count")).thenReturn(count);
        when(stateRows.getLong("sum")).thenReturn(sum);
    }

    @Test
    void anEventAfterTheLanePositionChangesTheStateAndMovesThePositionInOneTransaction() throws Exception {
        lanePositionIs(6);
        stateIs(1, 3);
        PostgresApplySink sink = sink();

        assertThat(sink.write(event(5))).isEqualTo(Outcome.STORED);

        InOrder order = inOrder(updateState, savePosition, connection);
        order.verify(updateState).executeUpdate();
        order.verify(savePosition).executeUpdate();
        order.verify(connection).commit();
        verify(connection, never()).rollback();
    }

    @Test
    void theStateOfTheEventKeyGetsTheBodyTheNewCountAndTheNewSum() throws Exception {
        lanePositionIs(6);
        stateIs(1, 3);

        sink().write(event(5));

        verify(readState).setString(1, "k1");
        verify(updateState).setString(1, "{\"type\":\"order\"}");
        verify(updateState).setLong(2, 2);
        verify(updateState).setLong(3, 8);
        verify(updateState).setString(4, "k1");
    }

    @Test
    void thePositionSavedIsTheEventPositionInTheEventLane() throws Exception {
        lanePositionIs(6);
        stateIs(0, 0);

        sink().write(event(0));

        verify(savePosition).setString(1, "r");
        verify(savePosition).setString(2, "p0");
        verify(savePosition).setLong(3, 7);
    }

    @Test
    void aNewKeyIsInsertedWithTheEventKeyAndBodyBeforeItIsRead() throws Exception {
        lanePositionIs(6);
        stateIs(0, 0);

        sink().write(event(0));

        InOrder order = inOrder(insertState, readState);
        order.verify(insertState).executeUpdate();
        order.verify(readState).executeQuery();
        verify(insertState).setString(1, "k1");
        verify(insertState).setString(2, "{\"type\":\"order\"}");
    }

    @Test
    void aLaneWithNoSavedPositionIsApplied() throws Exception {
        laneHasNoPosition();
        stateIs(0, 0);

        assertThat(sink().write(event(5))).isEqualTo(Outcome.STORED);

        verify(updateState).setLong(2, 1);
        verify(updateState).setLong(3, 5);
        verify(connection).commit();
    }

    @ParameterizedTest(name = "lane position {0} is already applied")
    @ValueSource(longs = {7, 9})
    void anEventAtOrBeforeTheLanePositionIsPresentAndChangesNothing(long position) throws Exception {
        lanePositionIs(position);
        PostgresApplySink sink = sink();

        assertThat(sink.write(event(5))).isEqualTo(Outcome.PRESENT);

        verify(insertState, never()).executeUpdate();
        verify(updateState, never()).executeUpdate();
        verify(savePosition, never()).executeUpdate();
        verify(connection).commit();
        verify(connection, never()).rollback();
    }

    @Test
    void aSumThatWouldOverflowIsRejectedAndRolledBackWithoutChangingTheState() throws Exception {
        lanePositionIs(6);
        stateIs(1, Long.MAX_VALUE - 2);
        PostgresApplySink sink = sink();

        assertThat(sink.write(event(5))).isEqualTo(Outcome.VALUE_REJECTED);

        verify(connection).rollback();
        verify(connection, never()).commit();
        verify(updateState, never()).executeUpdate();
        verify(savePosition, never()).executeUpdate();
    }

    @Test
    void aSumThatReachesTheLargestIntegerIsStored() throws Exception {
        lanePositionIs(6);
        stateIs(1, Long.MAX_VALUE - 5);

        assertThat(sink().write(event(5))).isEqualTo(Outcome.STORED);

        verify(updateState).setLong(3, Long.MAX_VALUE);
        verify(connection).commit();
    }

    @Test
    void aFailureWhileUpdatingDropsTheConnectionAndCommitsNothing() throws Exception {
        lanePositionIs(6);
        stateIs(1, 3);
        when(updateState.executeUpdate()).thenThrow(new SQLException("connection lost", "08006"));
        PostgresApplySink sink = sink();

        Throwable thrown = catchThrowable(() -> sink.write(event(5)));

        assertThat(thrown).isInstanceOf(SinkFailure.class);
        assertThat(((SinkFailure) thrown).temporary()).isTrue();
        verify(session).reset();
        verify(connection, never()).commit();
    }

    @Test
    void aConstraintErrorIsAPermanentFailureAndDropsTheConnection() throws Exception {
        lanePositionIs(6);
        when(insertState.executeUpdate()).thenThrow(new SQLException("duplicate key", "23505"));
        PostgresApplySink sink = sink();

        Throwable thrown = catchThrowable(() -> sink.write(event(5)));

        assertThat(thrown).isInstanceOf(SinkFailure.class);
        assertThat(((SinkFailure) thrown).temporary()).isFalse();
        verify(session).reset();
    }

    @Test
    void closeDropsTheSession() throws Exception {
        sink().close();

        verify(session).reset();
    }
}
