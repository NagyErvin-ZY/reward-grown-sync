package dev.rewardlab.syncsoftware.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.json.Json;
import dev.rewardlab.syncsoftware.spec.Connections;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;

class KafkaSinkTest {

    private static final String TOPIC = "out";
    private static final Duration CLOSE_WAIT = Duration.ofSeconds(1);

    private static KafkaSink sink() {
        return new KafkaSink(new Connections.Kafka("127.0.0.1:1"), TOPIC);
    }

    private static Event event(String id, String key) {
        ObjectNode body = Json.newObject();
        body.put("type", "order");
        return new Event(id, key, body, "p0", 0, 0);
    }

    private static Future<RecordMetadata> acknowledged() {
        return CompletableFuture.completedFuture(null);
    }

    /** A send that fails with the given cause, as a broker refusal does. No broker is involved. */
    private static Future<RecordMetadata> refusedWith(Exception cause) {
        CompletableFuture<RecordMetadata> future = new CompletableFuture<>();
        future.completeExceptionally(cause);
        return future;
    }

    /** Every producer that the sink creates is a mock. Each send is acknowledged at once. */
    private static MockedConstruction<KafkaProducer> acknowledgingProducers() {
        return mockConstruction(KafkaProducer.class,
                (producer, context) -> when(producer.send(any())).thenReturn(acknowledged()));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ProducerRecord<String, String> sentRecord(KafkaProducer<String, String> producer) {
        ArgumentCaptor<ProducerRecord<String, String>> captor =
                (ArgumentCaptor) ArgumentCaptor.forClass(ProducerRecord.class);
        verify(producer).send(captor.capture());
        return captor.getValue();
    }

    @Test
    void aWrittenEventIsStoredWhenItsRecordIsAcknowledged() throws Exception {
        try (MockedConstruction<KafkaProducer> producers = acknowledgingProducers()) {
            assertThat(sink().write(event("evt-1", "k"))).isEqualTo(Outcome.STORED);
        }
    }

    @Test
    void theRecordHasTheTopicKeyJsonBodyAndSyncIdOfTheEvent() throws Exception {
        try (MockedConstruction<KafkaProducer> producers = acknowledgingProducers()) {
            sink().write(event("evt-1", "k"));

            ProducerRecord<String, String> record = sentRecord(producers.constructed().get(0));

            assertThat(record.topic()).isEqualTo(TOPIC);
            assertThat(record.key()).isEqualTo("k");
            assertThat(record.value()).isEqualTo("{\"type\":\"order\"}");
            assertThat(record.headers().lastHeader(KafkaSource.SYNC_ID).value())
                    .isEqualTo("evt-1".getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void theProducerAcknowledgesFromAllReplicasWithIdempotenceAndStringSerializers() throws Exception {
        List<Map<String, Object>> configs = new ArrayList<>();
        try (MockedConstruction<KafkaProducer> producers = mockConstruction(KafkaProducer.class,
                (producer, context) -> {
                    configs.add((Map<String, Object>) context.arguments().get(0));
                    when(producer.send(any())).thenReturn(acknowledged());
                })) {
            sink().write(event("evt-1", "k"));
        }

        assertThat(configs.get(0))
                .containsEntry(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "127.0.0.1:1")
                .containsEntry(ProducerConfig.ACKS_CONFIG, "all")
                .containsEntry(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true")
                .containsEntry(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName())
                .containsEntry(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
    }

    @Test
    void theProducerIsOpenedOnceAndSendsEveryLaterEventToIt() throws Exception {
        try (MockedConstruction<KafkaProducer> producers = acknowledgingProducers()) {
            KafkaSink sink = sink();

            sink.write(event("evt-1", "k"));
            sink.write(event("evt-2", "k"));

            assertThat(producers.constructed()).hasSize(1);
            verify(producers.constructed().get(0), times(2)).send(any());
        }
    }

    @Test
    void closingTheSinkClosesItsProducerWithAOneSecondWait() throws Exception {
        try (MockedConstruction<KafkaProducer> producers = acknowledgingProducers()) {
            KafkaSink sink = sink();
            sink.write(event("evt-1", "k"));

            sink.close();

            verify(producers.constructed().get(0)).close(CLOSE_WAIT);
        }
    }

    @Test
    void closingASinkThatWroteNothingOpensNoProducer() {
        try (MockedConstruction<KafkaProducer> producers = mockConstruction(KafkaProducer.class)) {
            sink().close();

            assertThat(producers.constructed()).isEmpty();
        }
    }

    @Test
    void aRefusalOfTheBrokerIsPermanentAndClosesTheProducer() {
        try (MockedConstruction<KafkaProducer> producers = mockConstruction(KafkaProducer.class,
                (producer, context) -> when(producer.send(any()))
                        .thenReturn(refusedWith(new RecordTooLargeException("too large"))))) {
            SinkFailure failure = assertThrows(SinkFailure.class, () -> sink().write(event("evt-1", "k")));

            assertThat(failure.temporary()).isFalse();
            verify(producers.constructed().get(0)).close(CLOSE_WAIT);
        }
    }

    @Test
    void aTimeoutOfTheBrokerIsTemporary() {
        try (MockedConstruction<KafkaProducer> producers = mockConstruction(KafkaProducer.class,
                (producer, context) -> when(producer.send(any()))
                        .thenReturn(refusedWith(new TimeoutException("slow"))))) {
            SinkFailure failure = assertThrows(SinkFailure.class, () -> sink().write(event("evt-1", "k")));

            assertThat(failure.temporary()).isTrue();
        }
    }

    @Test
    void aFailureOfTheSendItselfIsTemporaryAndClosesTheProducer() {
        try (MockedConstruction<KafkaProducer> producers = mockConstruction(KafkaProducer.class,
                (producer, context) -> when(producer.send(any()))
                        .thenThrow(new KafkaException("producer closed")))) {
            SinkFailure failure = assertThrows(SinkFailure.class, () -> sink().write(event("evt-1", "k")));

            assertThat(failure.temporary()).isTrue();
            verify(producers.constructed().get(0)).close(CLOSE_WAIT);
        }
    }

    @Test
    void anInterruptWhileWaitingIsTemporaryAndKeepsTheInterruptForTheCaller() throws Exception {
        Future<RecordMetadata> pending = mock(Future.class);
        when(pending.get()).thenThrow(new InterruptedException("stop"));
        try (MockedConstruction<KafkaProducer> producers = mockConstruction(KafkaProducer.class,
                (producer, context) -> when(producer.send(any())).thenReturn(pending))) {
            try {
                SinkFailure failure = assertThrows(SinkFailure.class, () -> sink().write(event("evt-1", "k")));

                assertThat(failure.temporary()).isTrue();
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
                verify(producers.constructed().get(0)).close(CLOSE_WAIT);
            } finally {
                Thread.interrupted();
            }
        }
    }

    @Test
    void afterAFailedWriteTheNextWriteOpensANewProducer() {
        try (MockedConstruction<KafkaProducer> producers = mockConstruction(KafkaProducer.class,
                (producer, context) -> when(producer.send(any()))
                        .thenThrow(new KafkaException("producer closed")))) {
            KafkaSink sink = sink();
            assertThrows(SinkFailure.class, () -> sink.write(event("evt-1", "k")));

            assertThrows(SinkFailure.class, () -> sink.write(event("evt-2", "k")));

            assertThat(producers.constructed()).hasSize(2);
            verify(producers.constructed().get(0)).close(CLOSE_WAIT);
        }
    }
}
