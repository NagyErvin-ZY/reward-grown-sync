package dev.rewardlab.syncsoftware.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.spec.Connections;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;

class KafkaSourceTest {

    private static final String TOPIC = "orders";
    private static final Duration CLOSE_WAIT = Duration.ofSeconds(1);

    private static KafkaSource source() {
        return new KafkaSource(new Connections.Kafka("127.0.0.1:1"), "billing", TOPIC);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** A record of partition 2 at the given offset. No broker is involved. */
    private static ConsumerRecord<String, String> record(long offset, String key, String value, Headers headers) {
        return new ConsumerRecord<>(TOPIC, 2, offset, 0L, TimestampType.CREATE_TIME, 0, 0, key, value, headers,
                Optional.empty());
    }

    private static ConsumerRecords<String, String> batch(ConsumerRecord<String, String> record) {
        TopicPartition partition = new TopicPartition(TOPIC, 2);
        return new ConsumerRecords<>(Map.of(partition, List.of(record)),
                Map.of(partition, new OffsetAndMetadata(record.offset() + 1)));
    }

    /** Every consumer that the source creates is a mock. Its poll returns the given records. */
    private static MockedConstruction<KafkaConsumer> brokerReturns(ConsumerRecords<String, String> records) {
        return mockConstruction(KafkaConsumer.class,
                (consumer, context) -> when(consumer.poll(any(Duration.class))).thenReturn(records));
    }

    private static Incoming incomingAt(long position) {
        return new Incoming("evt-" + position, "k", "{}", "p2", position, true);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> configOf(MockedConstruction.Context context) {
        return (Map<String, Object>) context.arguments().get(0);
    }

    @Test
    void pollReturnsTheRecordWithItsSyncIdAndItsPartitionAsLaneAndOffsetAsPosition() {
        Headers headers = new RecordHeaders().add("sync-id", bytes("evt-9"));

        try (MockedConstruction<KafkaConsumer> consumers =
                     brokerReturns(batch(record(17, "k", "{\"a\":1}", headers)))) {
            assertThat(source().poll()).containsExactly(new Incoming("evt-9", "k", "{\"a\":1}", "p2", 17, true));
        }
    }

    @Test
    void aRecordWithoutASyncIdIsIdentifiedByItsTopicPartitionAndOffset() {
        try (MockedConstruction<KafkaConsumer> consumers =
                     brokerReturns(batch(record(17, "k", "{}", new RecordHeaders())))) {
            assertThat(source().poll()).containsExactly(new Incoming("orders:2:17", "k", "{}", "p2", 17, true));
        }
    }

    @Test
    void aRecordWithAnEmptySyncIdIsIdentifiedByItsTopicPartitionAndOffset() {
        Headers headers = new RecordHeaders().add("sync-id", bytes(""));

        try (MockedConstruction<KafkaConsumer> consumers = brokerReturns(batch(record(17, "k", "{}", headers)))) {
            assertThat(source().poll()).containsExactly(new Incoming("orders:2:17", "k", "{}", "p2", 17, true));
        }
    }

    @Test
    void aRecordWithoutKeyOrValueHasAnEmptyKeyAndPayload() {
        try (MockedConstruction<KafkaConsumer> consumers =
                     brokerReturns(batch(record(17, null, null, new RecordHeaders())))) {
            assertThat(source().poll()).containsExactly(new Incoming("orders:2:17", "", "", "p2", 17, true));
        }
    }

    @Test
    void theConsumerJoinsTheGroupOfTheRouteAndLeavesTheOffsetCommitsToTheSource() {
        List<Map<String, Object>> configs = new ArrayList<>();

        try (MockedConstruction<KafkaConsumer> consumers = mockConstruction(KafkaConsumer.class,
                (consumer, context) -> configs.add(configOf(context)))) {
            source().commit(incomingAt(17));
        }

        Map<String, Object> config = configs.get(0);
        assertThat(config)
                .containsEntry(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, "127.0.0.1:1")
                .containsEntry(ConsumerConfig.GROUP_ID_CONFIG, "sync.billing")
                .containsEntry(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
    }

    @Test
    void theConsumerSubscribesOnlyToTheTopicOfTheRoute() {
        try (MockedConstruction<KafkaConsumer> consumers = mockConstruction(KafkaConsumer.class)) {
            source().commit(incomingAt(17));

            verify(consumers.constructed().get(0)).subscribe(List.of(TOPIC));
        }
    }

    @Test
    void aCommitStoresTheNextOffsetOfTheRecordsPartition() {
        try (MockedConstruction<KafkaConsumer> consumers = mockConstruction(KafkaConsumer.class)) {
            source().commit(incomingAt(17));

            verify(consumers.constructed().get(0))
                    .commitSync(Map.of(new TopicPartition(TOPIC, 2), new OffsetAndMetadata(18)));
        }
    }

    @Test
    void closeClosesTheConsumerWithAOneSecondWait() {
        try (MockedConstruction<KafkaConsumer> consumers = brokerReturns(ConsumerRecords.empty())) {
            KafkaSource source = source();
            source.poll();

            source.close();

            verify(consumers.constructed().get(0)).close(CLOSE_WAIT);
        }
    }

    @Test
    void closingASourceThatNeverOpenedAConsumerOpensNoConsumer() {
        try (MockedConstruction<KafkaConsumer> consumers = mockConstruction(KafkaConsumer.class)) {
            source().close();

            assertThat(consumers.constructed()).isEmpty();
        }
    }

    @Test
    void theConsumerIsOpenedOnceUntilTheSourceIsClosedAndThenOpenedAgain() {
        try (MockedConstruction<KafkaConsumer> consumers = brokerReturns(ConsumerRecords.empty())) {
            KafkaSource source = source();
            source.poll();
            source.poll();
            assertThat(consumers.constructed()).hasSize(1);

            source.close();
            source.poll();

            assertThat(consumers.constructed()).hasSize(2);
        }
    }

    @Test
    void aFailedPollClosesTheConsumerAndRethrowsTheFailure() {
        try (MockedConstruction<KafkaConsumer> consumers = mockConstruction(KafkaConsumer.class,
                (consumer, context) -> when(consumer.poll(any(Duration.class)))
                        .thenThrow(new KafkaException("broker gone")))) {
            KafkaSource source = source();

            assertThatThrownBy(source::poll).isInstanceOf(KafkaException.class).hasMessage("broker gone");

            verify(consumers.constructed().get(0)).close(CLOSE_WAIT);
        }
    }

    @Test
    void aFailedCommitClosesTheConsumerAndRethrowsTheFailure() {
        try (MockedConstruction<KafkaConsumer> consumers = mockConstruction(KafkaConsumer.class,
                (consumer, context) -> doThrow(new KafkaException("commit refused"))
                        .when(consumer).commitSync(anyMap()))) {
            KafkaSource source = source();

            assertThatThrownBy(() -> source.commit(incomingAt(17)))
                    .isInstanceOf(KafkaException.class).hasMessage("commit refused");

            verify(consumers.constructed().get(0)).close(CLOSE_WAIT);
        }
    }

    @Test
    void aFailingCloseAfterAFailedCommitDoesNotHideTheCommitFailure() {
        try (MockedConstruction<KafkaConsumer> consumers = mockConstruction(KafkaConsumer.class,
                (consumer, context) -> {
                    doThrow(new KafkaException("commit refused")).when(consumer).commitSync(anyMap());
                    doThrow(new KafkaException("close failed")).when(consumer).close(any(Duration.class));
                })) {
            KafkaSource source = source();

            assertThatThrownBy(() -> source.commit(incomingAt(17)))
                    .isInstanceOf(KafkaException.class).hasMessage("commit refused");

            verify(consumers.constructed().get(0)).close(CLOSE_WAIT);
        }
    }
}
