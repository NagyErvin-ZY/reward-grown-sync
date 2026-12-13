package dev.rewardlab.syncsoftware.it.kafka;

import dev.rewardlab.syncsoftware.it.model.Canonical;
import dev.rewardlab.syncsoftware.it.model.Row;
import dev.rewardlab.syncsoftware.it.model.SinkFixture;
import dev.rewardlab.syncsoftware.it.model.SourceFixture;
import java.util.ArrayList;
import java.util.List;

/** A Kafka topic, used as a source or as a sink of a test route. */
public final class KafkaFixture implements SourceFixture, SinkFixture {

    private final String topic;

    public KafkaFixture(String topic) {
        this.topic = topic;
    }

    @Override
    public String fromYaml() {
        return "{ kafka: { topic: " + topic + " } }";
    }

    @Override
    public String toYaml() {
        return fromYaml();
    }

    @Override
    public void create() throws Exception {
        KafkaTestClient.createTopic(topic);
    }

    @Override
    public void seed(List<Row> rows) throws Exception {
        KafkaTestClient.produce(topic, rows);
    }

    @Override
    public List<String> read(List<Row> rows) throws Exception {
        List<String> lines = new ArrayList<>();
        for (Row row : KafkaTestClient.readAll(topic)) {
            lines.add(Canonical.appendLine(row.id(), row.key(), row.body()));
        }
        return lines;
    }

    @Override
    public void drop(String route, List<Row> rows) throws Exception {
        KafkaTestClient.deleteTopic(topic);
    }
}
