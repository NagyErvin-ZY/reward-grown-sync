package dev.rewardlab.syncsoftware.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.rewardlab.syncsoftware.engine.Incoming;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;

class PostgresOutboxSourceTest {

    private static final String TABLE = "orders_outbox";
    private static final String LOAD_CURSOR = "select pos from sync_cursor";
    private static final String SAVE_CURSOR = "insert into sync_cursor";
    private static final String READ_ROWS = "select seq, id, key, body from";
    private static final String ALLOCATED = "select coalesce(pg_sequence_last_value";
    private static final String IN_FLIGHT = "select count(*) from pg_snapshot_xip";

    private final PostgresSession session = mock(PostgresSession.class);
    private final Connection connection = mock(Connection.class);
    private final PreparedStatement loadStatement = mock(PreparedStatement.class);
    private final PreparedStatement saveStatement = mock(PreparedStatement.class);
    private final PreparedStatement readStatement = mock(PreparedStatement.class);
    private final PreparedStatement allocatedStatement = mock(PreparedStatement.class);
    private final PreparedStatement inFlightStatement = mock(PreparedStatement.class);
    private final ResultSet loadRows = mock(ResultSet.class);
    private final ResultSet readRows = mock(ResultSet.class);
    private final ResultSet allocatedRows = mock(ResultSet.class);
    private final ResultSet inFlightRows = mock(ResultSet.class);

    /** A source whose connection answers each statement of the poll and commit protocol with a mock. */
    private PostgresOutboxSource source() throws SQLException {
        when(session.connection()).thenReturn(connection);
        when(connection.prepareStatement(startsWith(LOAD_CURSOR))).thenReturn(loadStatement);
        when(connection.prepareStatement(startsWith(SAVE_CURSOR))).thenReturn(saveStatement);
        when(connection.prepareStatement(startsWith(READ_ROWS))).thenReturn(readStatement);
        when(connection.prepareStatement(startsWith(ALLOCATED))).thenReturn(allocatedStatement);
        when(connection.prepareStatement(startsWith(IN_FLIGHT))).thenReturn(inFlightStatement);
        when(loadStatement.executeQuery()).thenReturn(loadRows);
        when(readStatement.executeQuery()).thenReturn(readRows);
        when(allocatedStatement.executeQuery()).thenReturn(allocatedRows);
        when(inFlightStatement.executeQuery()).thenReturn(inFlightRows);
        return new PostgresOutboxSource(session, "r", TABLE);
    }

    private void savedPositionIs(long position) throws SQLException {
        when(loadRows.next()).thenReturn(true);
        when(loadRows.getLong(1)).thenReturn(position);
    }

    private void noSavedPosition() throws SQLException {
        when(loadRows.next()).thenReturn(false);
    }

    private void allocatedIs(long sequence) throws SQLException {
        when(allocatedRows.next()).thenReturn(true);
        when(allocatedRows.getLong(1)).thenReturn(sequence);
    }

    private void transactionsInFlightAre(long count) throws SQLException {
        when(inFlightRows.next()).thenReturn(true);
        when(inFlightRows.getLong(1)).thenReturn(count);
    }

    /** The outbox holds one row for each seq, with the id "e" + seq, the key "k" and the body "{}". */
    private void outboxHolds(long... seqs) throws SQLException {
        int[] current = {-1};
        when(readRows.next()).thenAnswer(call -> ++current[0] < seqs.length);
        when(readRows.getLong("seq")).thenAnswer(call -> seqs[current[0]]);
        when(readRows.getString("id")).thenAnswer(call -> "e" + seqs[current[0]]);
        when(readRows.getString("key")).thenReturn("k");
        when(readRows.getString("body")).thenReturn("{}");
    }

    @Test
    void aFirstPollWithNoSavedPositionReadsFromTheStart() throws SQLException {
        noSavedPosition();
        allocatedIs(0);
        transactionsInFlightAre(0);
        outboxHolds();

        source().poll();

        verify(readStatement).setLong(1, 0);
    }

    @Test
    void aPollStartsAfterTheSavedPositionOfTheRouteAndLane() throws SQLException {
        savedPositionIs(4);
        allocatedIs(4);
        transactionsInFlightAre(0);
        outboxHolds();

        source().poll();

        verify(loadStatement).setString(1, "r");
        verify(loadStatement).setString(2, "outbox");
        verify(readStatement).setLong(1, 4);
    }

    @Test
    void theRowsAfterTheCursorAreReadInSequenceOrderWithTheirIdKeyAndBody() throws SQLException {
        savedPositionIs(0);
        allocatedIs(3);
        transactionsInFlightAre(0);
        outboxHolds(1, 2, 3);

        List<Incoming> items = source().poll();

        assertThat(items).containsExactly(
                new Incoming("e1", "k", "{}", "outbox", 1, true),
                new Incoming("e2", "k", "{}", "outbox", 2, true),
                new Incoming("e3", "k", "{}", "outbox", 3, true));
    }

    @Test
    void aGapWaitsWhileATransactionIsInFlight() throws SQLException {
        savedPositionIs(5);
        allocatedIs(7);
        transactionsInFlightAre(1);
        outboxHolds(7);

        assertThat(source().poll()).isEmpty();
    }

    @Test
    void aGapIsSkippedWhenEveryValueOfItWasAllocatedAndNoTransactionIsInFlight() throws SQLException {
        savedPositionIs(5);
        allocatedIs(7);
        transactionsInFlightAre(0);
        outboxHolds(7);

        assertThat(source().poll()).containsExactly(new Incoming("e7", "k", "{}", "outbox", 7, true));
    }

    @Test
    void aGapStaysWhenAValueOfItIsNotAllocatedYet() throws SQLException {
        savedPositionIs(5);
        allocatedIs(6);
        transactionsInFlightAre(0);
        outboxHolds(8);

        assertThat(source().poll()).isEmpty();
    }

    @Test
    void aGapEndingAtTheLastAllocatedValueIsSkipped() throws SQLException {
        savedPositionIs(5);
        allocatedIs(6);
        transactionsInFlightAre(0);
        outboxHolds(7);

        assertThat(source().poll()).containsExactly(new Incoming("e7", "k", "{}", "outbox", 7, true));
    }

    @Test
    void theRowsAtTheNextSequencesAreReadOneAfterAnotherWhileATransactionIsInFlight() throws SQLException {
        savedPositionIs(5);
        allocatedIs(7);
        transactionsInFlightAre(1);
        outboxHolds(6, 7);

        assertThat(source().poll()).containsExactly(
                new Incoming("e6", "k", "{}", "outbox", 6, true),
                new Incoming("e7", "k", "{}", "outbox", 7, true));
    }

    @Test
    void theAllocatedSequenceIsLookedUpByTheQuotedTableName() throws SQLException {
        noSavedPosition();
        allocatedIs(0);
        transactionsInFlightAre(0);
        outboxHolds();

        source().poll();

        verify(allocatedStatement).setString(1, "\"orders_outbox\"");
    }

    @Test
    void aCommitSavesThePositionOfTheRouteAndLane() throws SQLException {
        source().commit(new Incoming("e5", "k", "{}", "outbox", 5, true));

        verify(saveStatement).setString(1, "r");
        verify(saveStatement).setString(2, "outbox");
        verify(saveStatement).setLong(3, 5);
        verify(saveStatement).executeUpdate();
    }

    @Test
    void aPollAfterACommitReadsAfterTheCommittedPosition() throws SQLException {
        PostgresOutboxSource source = source();
        source.commit(new Incoming("e5", "k", "{}", "outbox", 5, true));
        allocatedIs(5);
        transactionsInFlightAre(0);
        outboxHolds();

        source.poll();

        verify(readStatement).setLong(1, 5);
    }

    @Test
    void aFailedCommitResetsTheSessionAndThrows() throws SQLException {
        PostgresOutboxSource source = source();
        when(connection.prepareStatement(startsWith(SAVE_CURSOR))).thenThrow(new SQLException("connection lost"));

        assertThatThrownBy(() -> source.commit(new Incoming("e5", "k", "{}", "outbox", 5, true)))
                .isInstanceOf(SQLException.class)
                .hasMessage("connection lost");
        verify(session).reset();
    }

    @Test
    void aFailedPollResetsTheSessionAndThrows() throws SQLException {
        PostgresOutboxSource source = source();
        when(session.connection()).thenThrow(new SQLException("connection lost"));

        assertThatThrownBy(source::poll)
                .isInstanceOf(SQLException.class)
                .hasMessage("connection lost");
        verify(session).reset();
    }

    @Test
    void closingTheSourceResetsTheSession() throws SQLException {
        source().close();

        verify(session).reset();
    }
}
