package dev.rewardlab.syncsoftware.nats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.spec.Connections;
import dev.rewardlab.syncsoftware.spec.SourceSpec;
import dev.rewardlab.syncsoftware.spec.SystemKind;
import io.nats.client.Connection;
import io.nats.client.JetStream;
import io.nats.client.JetStreamManagement;
import io.nats.client.JetStreamSubscription;
import io.nats.client.Message;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.PullSubscribeOptions;
import io.nats.client.api.AckPolicy;
import io.nats.client.api.ConsumerConfiguration;
import io.nats.client.api.DeliverPolicy;
import io.nats.client.impl.Headers;
import io.nats.client.impl.NatsJetStreamMetaData;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

class NatsSourceTest {

    private static NatsSource source() {
        SourceSpec from = new SourceSpec(SystemKind.NATS, "orders.>", "S", 1000);
        return new NatsSource(new Connections.Nats("nats://127.0.0.1:1"), "orders", from);
    }

    /** A delivered message with the stream sequence, the data and the headers. No server is involved. */
    private static Message message(long sequence, String data, Headers headers) {
        NatsJetStreamMetaData metaData = mock(NatsJetStreamMetaData.class);
        when(metaData.streamSequence()).thenReturn(sequence);
        Message message = mock(Message.class);
        when(message.metaData()).thenReturn(metaData);
        when(message.getData()).thenReturn(data == null ? null : data.getBytes(StandardCharsets.UTF_8));
        when(message.getHeaders()).thenReturn(headers);
        return message;
    }

    private static Incoming committedAt(long position) {
        return new Incoming("committed-" + position, "k", "{}", "nats", position, true);
    }

    /** A connection whose JetStream handles are mocks, so no server is involved. */
    private static Connection connection(JetStreamManagement management, JetStreamSubscription subscription)
            throws Exception {
        JetStream jetStream = mock(JetStream.class);
        when(jetStream.subscribe(eq("orders.>"), any(PullSubscribeOptions.class))).thenReturn(subscription);
        Connection connection = mock(Connection.class);
        when(connection.jetStream()).thenReturn(jetStream);
        when(connection.jetStreamManagement()).thenReturn(management);
        return connection;
    }

    /** Makes Nats.connect return the connection. The handle must be closed to restore the real method. */
    private static MockedStatic<Nats> natsConnectsTo(Connection connection) {
        MockedStatic<Nats> nats = mockStatic(Nats.class);
        nats.when(() -> Nats.connect(any(Options.class))).thenReturn(connection);
        return nats;
    }

    @Test
    void aMessageAtTheCommittedPositionIsAckedAndNotDeliveredAgain() {
        NatsSource source = source();
        source.commit(committedAt(5));
        Message redelivered = message(5, "{}", null);

        assertThat(source.admit(redelivered)).isEmpty();
        verify(redelivered).ack();
    }

    @Test
    void aMessageBeforeTheCommittedPositionIsAckedAndNotDeliveredAgain() {
        NatsSource source = source();
        source.commit(committedAt(5));
        Message older = message(4, "{}", null);

        assertThat(source.admit(older)).isEmpty();
        verify(older).ack();
    }

    @Test
    void aMessageAfterTheCommittedPositionIsDeliveredWithItsIdAndKey() {
        NatsSource source = source();
        source.commit(committedAt(5));
        Message next = message(6, "{\"type\":\"order\"}", new Headers().put("Nats-Msg-Id", "m6").put("Sync-Key", "k6"));

        assertThat(source.admit(next)).containsExactly(
                new Incoming("m6", "k6", "{\"type\":\"order\"}", "nats", 6, true));
        verify(next, never()).ack();
    }

    @Test
    void aMessageWithoutHeadersGetsTheStreamAndSequenceAsIdAndAnEmptyKey() {
        Message message = message(3, "{}", null);

        assertThat(source().admit(message)).containsExactly(new Incoming("S:3", "", "{}", "nats", 3, true));
    }

    @Test
    void aMessageWithoutDataHasAnEmptyPayload() {
        Message message = message(3, null, null);

        assertThat(source().admit(message)).containsExactly(new Incoming("S:3", "", "", "nats", 3, true));
    }

    @Test
    void theDeliveredMessageIsAckedOnlyWhenItIsCommitted() {
        NatsSource source = source();
        Message message = message(6, "{}", null);
        Incoming delivered = source.admit(message).get(0);
        verify(message, never()).ack();

        source.commit(delivered);

        verify(message).ack();
    }

    @Test
    void aCommitWithNothingPendingOnlyMovesThePosition() {
        NatsSource source = source();

        assertThatCode(() -> source.commit(committedAt(5))).doesNotThrowAnyException();
        assertThat(source.admit(message(5, "{}", null))).isEmpty();
    }

    @Test
    void closingASourceThatNeverConnectedDoesNothing() {
        assertThatCode(() -> source().close()).doesNotThrowAnyException();
    }

    @Test
    void pollConnectsAndDeliversTheNextMessageWithItsIdAndKey() throws Exception {
        Message next = message(6, "{\"type\":\"order\"}", new Headers().put("Nats-Msg-Id", "m6").put("Sync-Key", "k6"));
        JetStreamSubscription subscription = mock(JetStreamSubscription.class);
        when(subscription.fetch(1, Duration.ofMillis(200))).thenReturn(List.of(next));
        Connection connection = connection(mock(JetStreamManagement.class), subscription);

        try (MockedStatic<Nats> nats = natsConnectsTo(connection)) {
            assertThat(source().poll()).containsExactly(
                    new Incoming("m6", "k6", "{\"type\":\"order\"}", "nats", 6, true));
        }
    }

    @Test
    void pollCreatesTheDurableConsumerOfTheRouteOnTheStream() throws Exception {
        JetStreamManagement management = mock(JetStreamManagement.class);
        JetStreamSubscription subscription = mock(JetStreamSubscription.class);
        when(subscription.fetch(1, Duration.ofMillis(200))).thenReturn(List.of());
        Connection connection = connection(management, subscription);
        ArgumentCaptor<ConsumerConfiguration> consumer = ArgumentCaptor.forClass(ConsumerConfiguration.class);

        try (MockedStatic<Nats> nats = natsConnectsTo(connection)) {
            assertThat(source().poll()).isEmpty();
        }

        verify(management).addOrUpdateConsumer(eq("S"), consumer.capture());
        assertThat(consumer.getValue().getDurable()).isEqualTo("sync_orders");
        assertThat(consumer.getValue().getFilterSubject()).isEqualTo("orders.>");
        assertThat(consumer.getValue().getAckPolicy()).isEqualTo(AckPolicy.Explicit);
        assertThat(consumer.getValue().getAckWait()).isEqualTo(Duration.ofMillis(1000));
        assertThat(consumer.getValue().getDeliverPolicy()).isEqualTo(DeliverPolicy.All);
        assertThat(consumer.getValue().getMaxAckPending()).isEqualTo(1L);
    }

    @Test
    void aFailedFetchClosesTheConnectionAndRethrowsTheFailure() throws Exception {
        JetStreamSubscription subscription = mock(JetStreamSubscription.class);
        when(subscription.fetch(1, Duration.ofMillis(200))).thenThrow(new IllegalStateException("connection lost"));
        Connection connection = connection(mock(JetStreamManagement.class), subscription);
        NatsSource source = source();

        try (MockedStatic<Nats> nats = natsConnectsTo(connection)) {
            assertThatThrownBy(source::poll).isInstanceOf(IllegalStateException.class).hasMessage("connection lost");
        }

        verify(connection).close();
    }

    @Test
    void closingAConnectedSourceClosesTheConnection() throws Exception {
        JetStreamSubscription subscription = mock(JetStreamSubscription.class);
        when(subscription.fetch(1, Duration.ofMillis(200))).thenReturn(List.of());
        Connection connection = connection(mock(JetStreamManagement.class), subscription);
        NatsSource source = source();

        try (MockedStatic<Nats> nats = natsConnectsTo(connection)) {
            source.poll();
            source.close();
        }

        verify(connection).close();
    }

    @Test
    void theConnectionIsOpenedOnceUntilTheSourceIsClosedAndThenOpenedAgain() throws Exception {
        JetStreamSubscription subscription = mock(JetStreamSubscription.class);
        when(subscription.fetch(1, Duration.ofMillis(200))).thenReturn(List.of());
        Connection connection = connection(mock(JetStreamManagement.class), subscription);
        NatsSource source = source();

        try (MockedStatic<Nats> nats = natsConnectsTo(connection)) {
            source.poll();
            source.poll();
            nats.verify(() -> Nats.connect(any(Options.class)), times(1));

            source.close();
            source.poll();
            nats.verify(() -> Nats.connect(any(Options.class)), times(2));
        }
    }
}
