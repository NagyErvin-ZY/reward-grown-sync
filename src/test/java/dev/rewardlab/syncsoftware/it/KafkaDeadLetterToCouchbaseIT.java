package dev.rewardlab.syncsoftware.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rewardlab.syncsoftware.it.couchbase.CouchbaseFixture;
import dev.rewardlab.syncsoftware.it.couchbase.CouchbaseTestClient;
import dev.rewardlab.syncsoftware.it.kafka.KafkaFixture;
import dev.rewardlab.syncsoftware.it.kafka.KafkaTestClient;
import dev.rewardlab.syncsoftware.it.model.Row;
import dev.rewardlab.syncsoftware.it.model.TestNames;
import dev.rewardlab.syncsoftware.json.Json;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A Kafka record that is not an event goes to a Couchbase DLQ feed, and the records after it are delivered. */
class KafkaDeadLetterToCouchbaseIT {

    private static final Duration LIMIT = Duration.ofSeconds(90);
    private static final Duration STOP = Duration.ofSeconds(10);

    @Test
    void aPoisonRecordReachesTheCouchbaseDeadLetterAndTheLaneContinues(@TempDir Path directory) throws Exception {
        String route = TestNames.lower("kcdead");
        String in = TestNames.topic("kcdead_in");
        String out = TestNames.topic("kcdead_out");
        String dead = TestNames.topic("kcdead_dlq");
        CouchbaseFixture outFeed = CouchbaseFixture.appendFeed(out);
        CouchbaseFixture deadFeed = CouchbaseFixture.appendFeed(dead);
        KafkaTestClient.createTopic(in);
        try {
            KafkaTestClient.produce(in, List.of(
                    new Row("p1", "k1", "not json"),
                    new Row("g1", "k2", "{\"type\":\"order\"}")));
            String yaml = Yaml.document(directory.resolve("stats.json"),
                    Yaml.route(route, new KafkaFixture(in).fromYaml(), outFeed.toYaml(), deadFeed.toYaml()));
            try (ProgramRun run = new ProgramRun(directory, yaml)) {
                run.start();
                Waiting.until("the dead letter", () -> CouchbaseTestClient.shared().readFeed(dead).size() == 1, LIMIT);
                Waiting.until("the good record", () -> CouchbaseTestClient.shared().readFeed(out).size() == 1, LIMIT);
                assertThat(run.terminate(STOP)).isZero();
            }
            List<Row> letters = CouchbaseTestClient.shared().readFeed(dead);
            assertThat(letters.get(0).id()).isEqualTo("dlq:" + route + ":p1");
            assertThat(letters.get(0).key()).isEqualTo("k1");
            JsonNode letter = Json.parse(letters.get(0).body());
            assertThat(letter.get("error").asText()).isEqualTo("parse");
            assertThat(letter.get("payload").asText()).isEqualTo("not json");
            assertThat(CouchbaseTestClient.shared().readFeed(out))
                    .containsExactly(new Row("g1", "k2", "{\"type\":\"order\"}"));
        } finally {
            outFeed.drop(route, List.of(new Row("g1", "k2", "{}")));
            deadFeed.drop(route, List.of(new Row("dlq:" + route + ":p1", "k1", "{}")));
            KafkaTestClient.deleteTopic(in);
            KafkaTestClient.deleteGroup("sync." + route);
        }
    }
}
