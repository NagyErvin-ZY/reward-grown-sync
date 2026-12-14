package dev.rewardlab.syncsoftware.nats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import io.nats.client.JetStreamApiException;
import io.nats.client.api.PublishAck;
import io.nats.client.impl.NatsMessage;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class NatsFailuresTest {

    /** The error that the client raises for a server reply with the given API error code. No server is involved. */
    private static JetStreamApiException apiError(int apiErrorCode) {
        String reply = "{\"error\":{\"code\":400,\"err_code\":" + apiErrorCode + ",\"description\":\"refused\"}}";
        NatsMessage message = NatsMessage.builder().subject("_ack").data(reply).build();
        Throwable failure = catchThrowable(() -> new PublishAck(message));
        assertThat(failure).isInstanceOf(JetStreamApiException.class);
        return (JetStreamApiException) failure;
    }

    @Test
    void anArgumentThatTheClientRefusesIsPermanent() {
        assertThat(NatsFailures.translate(new IllegalArgumentException("bad subject")).temporary()).isFalse();
    }

    @Test
    void aConnectionFailureIsTemporary() {
        assertThat(NatsFailures.translate(new IOException("connection reset")).temporary()).isTrue();
    }

    @Test
    void aMessageTooLargeForTheStreamIsPermanent() {
        assertThat(NatsFailures.translate(apiError(10054)).temporary()).isFalse();
    }

    @Test
    void anotherErrorOfTheServerIsTemporary() {
        assertThat(NatsFailures.translate(apiError(10059)).temporary()).isTrue();
    }
}
