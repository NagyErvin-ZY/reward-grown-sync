package dev.rewardlab.syncsoftware.it.nats;

import dev.rewardlab.syncsoftware.it.model.Canonical;
import dev.rewardlab.syncsoftware.it.model.Row;
import dev.rewardlab.syncsoftware.it.model.SinkFixture;
import dev.rewardlab.syncsoftware.it.model.SourceFixture;
import java.util.ArrayList;
import java.util.List;

/** A JetStream stream with one subject, used as a source or as a sink of a test route. */
public final class NatsFixture implements SourceFixture, SinkFixture {

    private final String stream;
    private final String subject;

    public NatsFixture(String stream, String subject) {
        this.stream = stream;
        this.subject = subject;
    }

    @Override
    public String fromYaml() {
        return "{ nats: { stream: " + stream + ", subject: " + subject + ", ack_wait_ms: 2000 } }";
    }

    @Override
    public String toYaml() {
        return "{ nats: { subject: " + subject + " } }";
    }

    @Override
    public void create() throws Exception {
        NatsTestClient.createStream(stream, subject);
    }

    @Override
    public void seed(List<Row> rows) throws Exception {
        NatsTestClient.publish(subject, rows);
    }

    @Override
    public List<String> read(List<Row> rows) throws Exception {
        List<String> lines = new ArrayList<>();
        for (Row row : NatsTestClient.readAll(stream)) {
            lines.add(Canonical.appendLine(row.id(), row.key(), row.body()));
        }
        return lines;
    }

    @Override
    public void drop(String route, List<Row> rows) throws Exception {
        NatsTestClient.deleteStream(stream);
    }
}
