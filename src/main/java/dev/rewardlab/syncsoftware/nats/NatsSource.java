package dev.rewardlab.syncsoftware.nats;

import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.engine.Source;
import dev.rewardlab.syncsoftware.ops.Quietly;
import dev.rewardlab.syncsoftware.spec.Connections;
import dev.rewardlab.syncsoftware.spec.SourceSpec;
import io.nats.client.Connection;
import io.nats.client.JetStreamSubscription;
import io.nats.client.Message;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.PullSubscribeOptions;
import io.nats.client.api.AckPolicy;
import io.nats.client.api.ConsumerConfiguration;
import io.nats.client.api.DeliverPolicy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * Reads one stream through the durable consumer {@code sync_<route>}. The lane is the stream sequence of the
 * filtered subject. One message is in flight at a time, so the messages keep their order even after a redelivery.
 */
public final class NatsSource implements Source {

    static final String MESSAGE_ID_HEADER = "Nats-Msg-Id";
    static final String SYNC_KEY_HEADER = "Sync-Key";

    private static final String LANE = "nats";
    private static final String DURABLE_PREFIX = "sync_";
    private static final Duration FETCH_WAIT = Duration.ofMillis(200);
    private static final Duration CONNECT_WAIT = Duration.ofSeconds(5);

    private final Connections.Nats settings;
    private final String route;
    private final String stream;
    private final String subject;
    private final long ackWaitMs;
    private Connection connection;
    private JetStreamSubscription subscription;
    private Message pending;
    private long acknowledged = -1;

    public NatsSource(Connections.Nats settings, String route, SourceSpec from) {
        this.settings = settings;
        this.route = route;
        this.stream = from.stream();
        this.subject = from.name();
        this.ackWaitMs = from.ackWaitMs();
    }

    @Override
    public List<Incoming> poll() throws Exception {
        try {
            List<Message> fetched = subscription().fetch(1, FETCH_WAIT);
            return fetched.isEmpty() ? List.of() : admit(fetched.get(0));
        } catch (Exception failure) {
            reset();
            throw failure;
        }
    }

    @Override
    public void commit(Incoming incoming) {
        if (pending != null) {
            pending.ack();
            pending = null;
        }
        acknowledged = incoming.position();
    }

    @Override
    public void close() {
        reset();
    }

    /** A message at or before the last acknowledged one is a redelivered copy: it is acknowledged and skipped. */
    List<Incoming> admit(Message message) {
        long sequence = message.metaData().streamSequence();
        if (sequence <= acknowledged) {
            message.ack();
            return List.of();
        }
        pending = message;
        return List.of(new Incoming(idOf(message, sequence), keyOf(message), payloadOf(message), LANE, sequence, true));
    }

    private String idOf(Message message, long sequence) {
        String id = header(message, MESSAGE_ID_HEADER);
        return id.isEmpty() ? stream + ":" + sequence : id;
    }

    private String keyOf(Message message) {
        return header(message, SYNC_KEY_HEADER);
    }

    private String payloadOf(Message message) {
        byte[] data = message.getData();
        return data == null ? "" : new String(data, StandardCharsets.UTF_8);
    }

    private static String header(Message message, String name) {
        String value = message.getHeaders() == null ? null : message.getHeaders().getFirst(name);
        return value == null ? "" : value;
    }

    private JetStreamSubscription subscription() throws Exception {
        if (subscription == null) {
            connection = Nats.connect(Options.builder().server(settings.url()).connectionTimeout(CONNECT_WAIT).build());
            ConsumerConfiguration consumer = consumerConfiguration();
            connection.jetStreamManagement().addOrUpdateConsumer(stream, consumer);
            subscription = connection.jetStream().subscribe(subject,
                    PullSubscribeOptions.builder().stream(stream).configuration(consumer).build());
        }
        return subscription;
    }

    private ConsumerConfiguration consumerConfiguration() {
        return ConsumerConfiguration.builder()
                .durable(DURABLE_PREFIX + route)
                .filterSubject(subject)
                .ackPolicy(AckPolicy.Explicit)
                .ackWait(Duration.ofMillis(ackWaitMs))
                .deliverPolicy(DeliverPolicy.All)
                .maxAckPending(1)
                .build();
    }

    private void reset() {
        Connection closing = connection;
        connection = null;
        subscription = null;
        pending = null;
        if (closing != null) {
            Quietly.attempt(closing::close);
        }
    }
}
