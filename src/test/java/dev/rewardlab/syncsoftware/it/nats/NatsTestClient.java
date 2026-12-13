package dev.rewardlab.syncsoftware.it.nats;

import dev.rewardlab.syncsoftware.it.model.Row;
import io.nats.client.Connection;
import io.nats.client.JetStream;
import io.nats.client.JetStreamManagement;
import io.nats.client.Nats;
import io.nats.client.api.MessageInfo;
import io.nats.client.api.StreamConfiguration;
import io.nats.client.api.StreamState;
import io.nats.client.impl.Headers;
import io.nats.client.impl.NatsMessage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Creates streams, publishes and reads messages on the real NATS server. */
public final class NatsTestClient {

    static final String URL = "nats://127.0.0.1:4222";

    private NatsTestClient() {
    }

    public static void createStream(String stream, String subject) throws Exception {
        try (Connection connection = Nats.connect(URL)) {
            connection.jetStreamManagement().addStream(
                    StreamConfiguration.builder().name(stream).subjects(subject).build());
        }
    }

    public static void deleteStream(String stream) throws Exception {
        try (Connection connection = Nats.connect(URL)) {
            connection.jetStreamManagement().deleteStream(stream);
        }
    }

    /** Publishes each row with the headers of SPEC section 6: Nats-Msg-Id = id and Sync-Key = key. */
    public static void publish(String subject, List<Row> rows) throws Exception {
        try (Connection connection = Nats.connect(URL)) {
            JetStream jetStream = connection.jetStream();
            for (Row row : rows) {
                Headers headers = new Headers();
                headers.put("Nats-Msg-Id", row.id());
                headers.put("Sync-Key", row.key());
                jetStream.publish(NatsMessage.builder().subject(subject).headers(headers)
                        .data(row.body().getBytes(StandardCharsets.UTF_8)).build());
            }
        }
    }

    /** Reads every message of the stream, in sequence order. */
    public static List<Row> readAll(String stream) throws Exception {
        List<Row> rows = new ArrayList<>();
        try (Connection connection = Nats.connect(URL)) {
            JetStreamManagement management = connection.jetStreamManagement();
            StreamState state = management.getStreamInfo(stream).getStreamState();
            if (state.getMsgCount() == 0) {
                return rows;
            }
            for (long sequence = state.getFirstSequence(); sequence <= state.getLastSequence(); sequence++) {
                MessageInfo message = management.getMessage(stream, sequence);
                Headers headers = message.getHeaders();
                rows.add(new Row(headers.getFirst("Nats-Msg-Id"), headers.getFirst("Sync-Key"),
                        new String(message.getData(), StandardCharsets.UTF_8)));
            }
        }
        return rows;
    }
}
