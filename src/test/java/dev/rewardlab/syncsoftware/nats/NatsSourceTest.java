package dev.rewardlab.syncsoftware.nats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.spec.Connections;
import io.nats.client.Message;
import io.nats.client.impl.Headers;
import io.nats.client.impl.NatsJetStreamMetaData;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class NatsSourceTest {

    private static NatsSource source() {
        return new NatsSource(new Connections.Nats("nats://127.0.0.1:1"), "orders", "S", "orders.>", 1000);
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
}
