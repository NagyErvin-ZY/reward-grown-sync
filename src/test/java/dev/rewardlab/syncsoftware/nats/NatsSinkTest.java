package dev.rewardlab.syncsoftware.nats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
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
import io.nats.client.Connection;
import io.nats.client.JetStream;
import io.nats.client.Message;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.api.PublishAck;
import io.nats.client.impl.NatsMessage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

class NatsSinkTest {

    private final Connection connection = mock(Connection.class);
    private final JetStream jetStream = mock(JetStream.class);

    private static NatsSink sink() {
        return new NatsSink(new Connections.Nats("nats://127.0.0.1:1"), "orders.created");
    }

    private static Event event() throws Exception {
        return new Event("a1", "k1", Json.parseObject("{\"type\":\"order\"}"), "p0", 7, 0);
    }

    /** The server's publish acknowledgement, built from its JSON reply. No server is involved. */
    private static PublishAck ack(boolean duplicate) throws Exception {
        String reply = "{\"stream\":\"orders\",\"seq\":1" + (duplicate ? ",\"duplicate\":true" : "") + "}";
        return new PublishAck(NatsMessage.builder().subject("_ack").data(reply).build());
    }

    /** Makes Nats.connect return the connection, and the connection return the JetStream mock. */
    private MockedStatic<Nats> natsConnectsTo() throws IOException {
        when(connection.jetStream()).thenReturn(jetStream);
        MockedStatic<Nats> nats = mockStatic(Nats.class);
        nats.when(() -> Nats.connect(any(Options.class))).thenReturn(connection);
        return nats;
    }

    @Test
    void aNewEventIsPublishedWithItsIdKeyAndBodyAndIsStored() throws Exception {
        when(jetStream.publish(any(Message.class))).thenReturn(ack(false));
        ArgumentCaptor<Message> published = ArgumentCaptor.forClass(Message.class);

        try (MockedStatic<Nats> nats = natsConnectsTo()) {
            assertThat(sink().write(event())).isEqualTo(Outcome.STORED);
        }

        verify(jetStream).publish(published.capture());
        Message message = published.getValue();
        assertThat(message.getSubject()).isEqualTo("orders.created");
        assertThat(message.getHeaders().getFirst("Nats-Msg-Id")).isEqualTo("a1");
        assertThat(message.getHeaders().getFirst("Sync-Key")).isEqualTo("k1");
        assertThat(new String(message.getData(), StandardCharsets.UTF_8)).isEqualTo("{\"type\":\"order\"}");
    }

    @Test
    void aRepeatedIdIsReportedAsPresentBecauseTheStreamDroppedTheCopy() throws Exception {
        when(jetStream.publish(any(Message.class))).thenReturn(ack(true));

        try (MockedStatic<Nats> nats = natsConnectsTo()) {
            assertThat(sink().write(event())).isEqualTo(Outcome.PRESENT);
        }
    }

    @Test
    void theConnectionIsOpenedOnceAndReusedByLaterWrites() throws Exception {
        when(jetStream.publish(any(Message.class))).thenReturn(ack(false));

        try (MockedStatic<Nats> nats = natsConnectsTo()) {
            NatsSink sink = sink();
            sink.write(event());
            sink.write(event());

            nats.verify(() -> Nats.connect(any(Options.class)), times(1));
            verify(jetStream, times(2)).publish(any(Message.class));
        }
    }

    @Test
    void aFailedPublishIsTemporaryAndClosesTheConnection() throws Exception {
        when(jetStream.publish(any(Message.class))).thenThrow(new IOException("connection reset"));

        try (MockedStatic<Nats> nats = natsConnectsTo()) {
            assertThatThrownBy(() -> sink().write(event()))
                    .isInstanceOfSatisfying(SinkFailure.class, failure -> assertThat(failure.temporary()).isTrue());
        }

        verify(connection).close();
    }

    @Test
    void aRefusedMessageIsAPermanentFailure() throws Exception {
        when(jetStream.publish(any(Message.class))).thenThrow(new IllegalArgumentException("bad subject"));

        try (MockedStatic<Nats> nats = natsConnectsTo()) {
            assertThatThrownBy(() -> sink().write(event()))
                    .isInstanceOfSatisfying(SinkFailure.class, failure -> assertThat(failure.temporary()).isFalse());
        }
    }

    @Test
    void theWriteAfterAFailedPublishConnectsAgain() throws Exception {
        when(jetStream.publish(any(Message.class)))
                .thenThrow(new IOException("connection reset"))
                .thenReturn(ack(false));

        try (MockedStatic<Nats> nats = natsConnectsTo()) {
            NatsSink sink = sink();
            assertThatThrownBy(() -> sink.write(event())).isInstanceOf(SinkFailure.class);

            assertThat(sink.write(event())).isEqualTo(Outcome.STORED);
            nats.verify(() -> Nats.connect(any(Options.class)), times(2));
        }
    }

    @Test
    void closingASinkClosesItsOpenConnection() throws Exception {
        when(jetStream.publish(any(Message.class))).thenReturn(ack(false));

        try (MockedStatic<Nats> nats = natsConnectsTo()) {
            NatsSink sink = sink();
            sink.write(event());
            sink.close();
        }

        verify(connection).close();
    }

    @Test
    void closingASinkThatNeverConnectedDoesNothing() {
        assertThatCode(() -> sink().close()).doesNotThrowAnyException();
    }
}
