package dev.rewardlab.syncsoftware.it.kafka;

import dev.rewardlab.syncsoftware.it.model.Row;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.apache.kafka.common.errors.GroupNotEmptyException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

/** Creates, fills and reads topics and consumer groups of the real Kafka server. */
public final class KafkaTestClient {

    static final String BOOTSTRAP = "127.0.0.1:19092";

    private static final long GROUP_DELETE_LIMIT_SECONDS = 45;
    private static final long GROUP_RETRY_MS = 500;

    private KafkaTestClient() {
    }

    public static void createTopic(String topic) throws Exception {
        try (Admin admin = admin()) {
            admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1))).all().get(30, TimeUnit.SECONDS);
        }
    }

    public static void deleteTopic(String topic) throws Exception {
        try (Admin admin = admin()) {
            admin.deleteTopics(List.of(topic)).all().get(30, TimeUnit.SECONDS);
        }
    }

    /**
     * Deletes a consumer group. A group keeps its members after a SIGKILL until their session times out,
     * so the delete is retried until the group is gone or the time limit is reached.
     */
    public static void deleteGroup(String group) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(GROUP_DELETE_LIMIT_SECONDS);
        while (true) {
            try (Admin admin = admin()) {
                admin.deleteConsumerGroups(List.of(group)).all().get(30, TimeUnit.SECONDS);
                return;
            } catch (ExecutionException failure) {
                if (failure.getCause() instanceof GroupIdNotFoundException) {
                    return;
                }
                if (!(failure.getCause() instanceof GroupNotEmptyException) || System.nanoTime() > deadline) {
                    throw failure;
                }
            }
            Thread.sleep(GROUP_RETRY_MS);
        }
    }

    /** Writes each row as a record: key = key, value = body, header sync-id = id. */
    public static void produce(String topic, List<Row> rows) throws Exception {
        Properties properties = new Properties();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP);
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(properties)) {
            for (Row row : rows) {
                ProducerRecord<String, String> record = new ProducerRecord<>(topic, row.key(), row.body());
                record.headers().add("sync-id", row.id().getBytes(StandardCharsets.UTF_8));
                producer.send(record).get();
            }
        }
    }

    /** Reads the single partition of a topic from the first offset up to the end at the time of the call. */
    public static List<Row> readAll(String topic) throws Exception {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP);
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        TopicPartition partition = new TopicPartition(topic, 0);
        List<Row> rows = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(properties)) {
            consumer.assign(List.of(partition));
            consumer.seekToBeginning(List.of(partition));
            long end = consumer.endOffsets(List.of(partition)).get(partition);
            while (consumer.position(partition) < end) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
                    rows.add(new Row(syncId(record), record.key(), record.value()));
                }
            }
        }
        return rows;
    }

    private static Admin admin() {
        return Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP));
    }

    private static String syncId(ConsumerRecord<String, String> record) {
        return new String(record.headers().lastHeader("sync-id").value(), StandardCharsets.UTF_8);
    }
}
