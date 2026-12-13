package dev.rewardlab.syncsoftware.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rewardlab.syncsoftware.it.couchbase.CouchbaseFixture;
import dev.rewardlab.syncsoftware.it.couchbase.CouchbaseTestClient;
import dev.rewardlab.syncsoftware.it.kafka.KafkaFixture;
import dev.rewardlab.syncsoftware.it.kafka.KafkaTestClient;
import dev.rewardlab.syncsoftware.it.model.Row;
import dev.rewardlab.syncsoftware.it.model.TestNames;
import dev.rewardlab.syncsoftware.it.nats.NatsTestClient;
import dev.rewardlab.syncsoftware.json.Json;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A Couchbase feed entry that is not an event goes to the DLQ with the number of its entry (SPEC section 5). */
class CouchbasePoisonIT {

    private static final Duration LIMIT = Duration.ofSeconds(60);
    private static final Duration STOP = Duration.ofSeconds(10);

    @Test
    void anUnusableEntryReachesTheNatsDeadLetterAndTheGoodEntryIsDelivered(@TempDir Path directory) throws Exception {
        String route = TestNames.lower("poison");
        String feed = TestNames.topic("poison_feed");
        String out = TestNames.topic("poison_out");
        String stream = TestNames.topic("poison_dlq");
        String subject = TestNames.subject("poison_dlq");
        CouchbaseTestClient couchbase = CouchbaseTestClient.shared();
        KafkaTestClient.createTopic(out);
        NatsTestClient.createStream(stream, subject);
        try {
            couchbase.appendBinary(feed, "not json");
            couchbase.appendText(feed, "{\"id\":\"\",\"key\":\"k\",\"body\":{\"type\":\"order\"}}");
            couchbase.appendEntry(feed, new Row("g1", "k", "{\"type\":\"order\"}"));
            String yaml = Yaml.document(directory.resolve("stats.json"),
                    Yaml.route(route, "{ couchbase: { feed: " + feed + " } }", new KafkaFixture(out).fromYaml(),
                            "{ nats: { subject: " + subject + " } }"));
            try (ProgramRun run = new ProgramRun(directory, yaml)) {
                run.start();
                Waiting.until("the dead letters", () -> NatsTestClient.readAll(stream).size() == 2, LIMIT);
                Waiting.until("the good entry", () -> KafkaTestClient.readAll(out).size() == 1, LIMIT);
                assertThat(run.terminate(STOP)).isZero();
            }
            List<Row> letters = NatsTestClient.readAll(stream);
            assertThat(letters.get(0).id()).isEqualTo("dlq:" + route + ":" + feed + ":1");
            JsonNode notJson = Json.parse(letters.get(0).body());
            assertThat(notJson.get("error").asText()).isEqualTo("parse");
            assertThat(notJson.get("id").asText()).isEqualTo(feed + ":1");
            assertThat(notJson.get("payload").asText()).isEqualTo("not json");
            assertThat(letters.get(1).id()).isEqualTo("dlq:" + route + ":" + feed + ":2");
            JsonNode notEntry = Json.parse(letters.get(1).body());
            assertThat(notEntry.get("error").asText()).isEqualTo("parse");
            assertThat(notEntry.get("id").asText()).isEqualTo(feed + ":2");
            assertThat(notEntry.get("payload").asText()).isEqualTo("{\"type\":\"order\"}");
            assertThat(KafkaTestClient.readAll(out)).containsExactly(new Row("g1", "k", "{\"type\":\"order\"}"));
        } finally {
            CouchbaseFixture.sourceFeed(feed).drop(route, List.of());
            KafkaTestClient.deleteTopic(out);
            NatsTestClient.deleteStream(stream);
            KafkaTestClient.deleteGroup("sync." + route);
        }
    }
}
