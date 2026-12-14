package dev.rewardlab.syncsoftware.kafka;

import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.engine.Source;
import dev.rewardlab.syncsoftware.ops.Quietly;
import dev.rewardlab.syncsoftware.spec.Connections;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;

/**
 * Reads all partitions of a topic. The lane is the partition and the position is the offset.
 * The committed offsets of the group {@code sync.<route>} are the checkpoint.
 */
public final class KafkaSource implements Source {

    /** The prefix of a lane name: lane p3 is partition 3. */
    static final String LANE_PREFIX = "p";
    /** The header that carries the id of the event. */
    static final String SYNC_ID = "sync-id";

    private static final Duration POLL_WAIT = Duration.ofMillis(200);
    private static final Duration CLOSE_WAIT = Duration.ofSeconds(1);

    private final Connections.Kafka settings;
    private final String route;
    private final String topic;
    private KafkaConsumer<String, String> consumer;

    public KafkaSource(Connections.Kafka settings, String route, String topic) {
        this.settings = settings;
        this.route = route;
        this.topic = topic;
    }

    @Override
    public List<Incoming> poll() {
        try {
            return fetch();
        } catch (KafkaException failure) {
            reset();
            throw failure;
        }
    }

    private List<Incoming> fetch() {
        ConsumerRecords<String, String> records = consumer().poll(POLL_WAIT);
        List<Incoming> items = new ArrayList<>(records.count());
        for (ConsumerRecord<String, String> record : records) {
            items.add(toIncoming(record));
        }
        return items;
    }

    @Override
    public void commit(Incoming incoming) {
        try {
            OffsetAndMetadata next = new OffsetAndMetadata(incoming.position() + 1);
            consumer().commitSync(Map.of(partitionOf(incoming), next));
        } catch (KafkaException failure) {
            reset();
            throw failure;
        }
    }

    @Override
    public void close() {
        reset();
    }

    private Incoming toIncoming(ConsumerRecord<String, String> record) {
        String key = Objects.requireNonNullElse(record.key(), "");
        String payload = Objects.requireNonNullElse(record.value(), "");
        return new Incoming(syncId(record), key, payload, LANE_PREFIX + record.partition(), record.offset(), true);
    }

    /** The sync-id header, or the topic, partition and offset when the header is missing or empty. */
    private String syncId(ConsumerRecord<String, String> record) {
        String value = Optional.ofNullable(record.headers().lastHeader(SYNC_ID))
                .map(Header::value)
                .map(bytes -> new String(bytes, StandardCharsets.UTF_8))
                .orElse("");
        return value.isEmpty() ? topic + ":" + record.partition() + ":" + record.offset() : value;
    }

    private TopicPartition partitionOf(Incoming incoming) {
        int partition = Integer.parseInt(incoming.lane().substring(LANE_PREFIX.length()));
        return new TopicPartition(topic, partition);
    }

    private KafkaConsumer<String, String> consumer() {
        if (consumer == null) {
            KafkaConsumer<String, String> created = new KafkaConsumer<>(properties());
            created.subscribe(List.of(topic));
            consumer = created;
        }
        return consumer;
    }

    private Map<String, Object> properties() {
        return Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, settings.bootstrap(),
                ConsumerConfig.GROUP_ID_CONFIG, "sync." + route,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false",
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.SESSION_TIMEOUT_MS_CONFIG, "6000",
                ConsumerConfig.HEARTBEAT_INTERVAL_MS_CONFIG, "1500",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName(),
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
    }

    private void reset() {
        KafkaConsumer<String, String> closing = consumer;
        consumer = null;
        if (closing != null) {
            Quietly.attempt(() -> closing.close(CLOSE_WAIT));
        }
    }
}
