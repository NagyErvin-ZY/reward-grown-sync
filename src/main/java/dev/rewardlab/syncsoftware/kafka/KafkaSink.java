package dev.rewardlab.syncsoftware.kafka;

import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.engine.Sink;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.ops.Quietly;
import dev.rewardlab.syncsoftware.spec.Connections;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.serialization.StringSerializer;

/** Appends each event to a topic. An idempotent producer and acknowledgements from all replicas. */
public final class KafkaSink implements Sink {

    private static final Duration CLOSE_WAIT = Duration.ofSeconds(1);

    private final Connections.Kafka settings;
    private final String topic;
    private KafkaProducer<String, String> producer;

    public KafkaSink(Connections.Kafka settings, String topic) {
        this.settings = settings;
        this.topic = topic;
    }

    @Override
    public Outcome write(Event event) throws SinkFailure {
        try {
            producer().send(recordOf(event)).get();
            return Outcome.STORED;
        } catch (ExecutionException | KafkaException failure) {
            reset();
            throw KafkaFailures.translate(failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            reset();
            throw SinkFailure.temporary(interrupted);
        }
    }

    @Override
    public void close() {
        reset();
    }

    private ProducerRecord<String, String> recordOf(Event event) {
        ProducerRecord<String, String> record = new ProducerRecord<>(topic, event.key(), event.body().toString());
        record.headers().add(KafkaSource.SYNC_ID, event.id().getBytes(StandardCharsets.UTF_8));
        return record;
    }

    private KafkaProducer<String, String> producer() {
        if (producer == null) {
            producer = new KafkaProducer<>(properties());
        }
        return producer;
    }

    private Map<String, Object> properties() {
        return Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, settings.bootstrap(),
                ProducerConfig.ACKS_CONFIG, "all",
                ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true",
                ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, "5000",
                ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "10000",
                ProducerConfig.MAX_BLOCK_MS_CONFIG, "5000",
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName(),
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
    }

    private void reset() {
        KafkaProducer<String, String> closing = producer;
        producer = null;
        if (closing != null) {
            Quietly.attempt(() -> closing.close(CLOSE_WAIT));
        }
    }
}
