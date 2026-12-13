package dev.rewardlab.syncsoftware.nats;

import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.engine.Sink;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.json.Json;
import dev.rewardlab.syncsoftware.ops.Quietly;
import dev.rewardlab.syncsoftware.spec.Connections;
import io.nats.client.Connection;
import io.nats.client.JetStream;
import io.nats.client.Message;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.api.PublishAck;
import io.nats.client.impl.Headers;
import io.nats.client.impl.NatsMessage;
import java.time.Duration;

/** Publishes each event to a subject of a JetStream stream. The stream drops a repeated message id. */
public final class NatsSink implements Sink {

    private static final Duration CONNECT_WAIT = Duration.ofSeconds(5);

    private final Connections.Nats settings;
    private final String subject;
    private Connection connection;

    public NatsSink(Connections.Nats settings, String subject) {
        this.settings = settings;
        this.subject = subject;
    }

    @Override
    public Outcome write(Event event) throws SinkFailure {
        try {
            PublishAck ack = publish(event);
            return ack.isDuplicate() ? Outcome.PRESENT : Outcome.STORED;
        } catch (Exception failure) {
            reset();
            throw NatsFailures.translate(failure);
        }
    }

    @Override
    public void close() {
        reset();
    }

    private PublishAck publish(Event event) throws Exception {
        Headers headers = new Headers();
        headers.put(NatsSource.MESSAGE_ID_HEADER, event.id());
        headers.put(NatsSource.SYNC_KEY_HEADER, event.key());
        Message message = NatsMessage.builder()
                .subject(subject)
                .headers(headers)
                .data(Json.utf8(event.body()))
                .build();
        return jetStream().publish(message);
    }

    private JetStream jetStream() throws Exception {
        if (connection == null) {
            connection = Nats.connect(Options.builder().server(settings.url()).connectionTimeout(CONNECT_WAIT).build());
        }
        return connection.jetStream();
    }

    private void reset() {
        Connection closing = connection;
        connection = null;
        if (closing != null) {
            Quietly.attempt(closing::close);
        }
    }
}
