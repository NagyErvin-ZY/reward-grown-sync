package dev.rewardlab.syncsoftware.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rewardlab.syncsoftware.it.kafka.KafkaFixture;
import dev.rewardlab.syncsoftware.it.kafka.KafkaTestClient;
import dev.rewardlab.syncsoftware.it.model.Row;
import dev.rewardlab.syncsoftware.it.model.TestNames;
import dev.rewardlab.syncsoftware.json.Json;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The program as a process: configuration errors, SIGTERM, statistics, dead letters and lane separation. */
class ProgramIT {

    private static final Duration LIMIT = Duration.ofSeconds(60);
    private static final Duration STOP = Duration.ofSeconds(10);

    @Test
    void invalidConfigurationExitsWithCodeTwoBeforeAnyConnection(@TempDir Path directory) throws Exception {
        try (ProgramRun run = new ProgramRun(directory, "routes: []\n")) {
            run.start();
            assertThat(run.awaitExit(Duration.ofSeconds(20))).isEqualTo(2);
            assertThat(run.log()).contains("config error:");
        }
    }

    @Test
    void sigtermExitsWithCodeZeroAndStatisticsCountTheOutcomes(@TempDir Path directory) throws Exception {
        String route = TestNames.lower("stats");
        String in = TestNames.topic("stats_in");
        String out = TestNames.topic("stats_out");
        KafkaTestClient.createTopic(in);
        KafkaTestClient.createTopic(out);
        try {
            KafkaTestClient.produce(in, List.of(
                    new Row("s1", "k", "{\"type\":\"order\"}"),
                    new Row("s2", "k", "{\"type\":\"other\"}")));
            String yaml = Yaml.document(directory.resolve("stats.json"),
                    Yaml.route(route, kafka(in), kafka(out), null));
            try (ProgramRun run = new ProgramRun(directory, yaml)) {
                run.start();
                Waiting.until("the statistics", () -> stat(run.statsFile(), route, "delivered") == 1
                        && stat(run.statsFile(), route, "filtered") == 1, LIMIT);
                assertThat(run.terminate(STOP)).isZero();
                assertThat(stat(run.statsFile(), route, "dlq")).isZero();
            }
        } finally {
            KafkaTestClient.deleteTopic(in);
            KafkaTestClient.deleteTopic(out);
            KafkaTestClient.deleteGroup("sync." + route);
        }
    }

    @Test
    void payloadThatIsNotJsonGoesToTheDeadLetterTopic(@TempDir Path directory) throws Exception {
        String route = TestNames.lower("dead");
        String in = TestNames.topic("dead_in");
        String out = TestNames.topic("dead_out");
        String dead = TestNames.topic("dead_letters");
        KafkaTestClient.createTopic(in);
        KafkaTestClient.createTopic(out);
        KafkaTestClient.createTopic(dead);
        try {
            KafkaTestClient.produce(in, List.of(new Row("p1", "k", "not json")));
            String yaml = Yaml.document(directory.resolve("stats.json"),
                    Yaml.route(route, kafka(in), kafka(out), kafka(dead)));
            try (ProgramRun run = new ProgramRun(directory, yaml)) {
                run.start();
                Waiting.until("the dead letter", () -> KafkaTestClient.readAll(dead).size() == 1, LIMIT);
                assertThat(run.terminate(STOP)).isZero();
            }
            List<Row> letters = KafkaTestClient.readAll(dead);
            assertThat(letters.get(0).id()).isEqualTo("dlq:" + route + ":p1");
            JsonNode letter = Json.parse(letters.get(0).body());
            assertThat(letter.get("error").asText()).isEqualTo("parse");
            assertThat(letter.get("payload").asText()).isEqualTo("not json");
            assertThat(KafkaTestClient.readAll(out)).isEmpty();
        } finally {
            KafkaTestClient.deleteTopic(in);
            KafkaTestClient.deleteTopic(out);
            KafkaTestClient.deleteTopic(dead);
            KafkaTestClient.deleteGroup("sync." + route);
        }
    }

    @Test
    void aRouteThatCannotProgressDoesNotStopAnotherRoute(@TempDir Path directory) throws Exception {
        String blocked = TestNames.lower("blocked");
        String open = TestNames.lower("open");
        String in1 = TestNames.topic("sep_in1");
        String in2 = TestNames.topic("sep_in2");
        String out2 = TestNames.topic("sep_out2");
        String noStream = TestNames.subject("nostream");
        KafkaTestClient.createTopic(in1);
        KafkaTestClient.createTopic(in2);
        KafkaTestClient.createTopic(out2);
        try {
            KafkaTestClient.produce(in1, List.of(new Row("b1", "k", "{\"type\":\"order\"}")));
            KafkaTestClient.produce(in2, List.of(new Row("o1", "k", "{\"type\":\"order\"}")));
            String yaml = Yaml.document(directory.resolve("stats.json"),
                    Yaml.route(blocked, kafka(in1), "{ nats: { subject: " + noStream + " } }", null),
                    Yaml.route(open, kafka(in2), kafka(out2), null));
            try (ProgramRun run = new ProgramRun(directory, yaml)) {
                run.start();
                Waiting.until("the open route", () -> KafkaTestClient.readAll(out2).size() == 1, LIMIT);
                assertThat(run.terminate(STOP)).isZero();
            }
            assertThat(KafkaTestClient.readAll(out2)).containsExactly(new Row("o1", "k", "{\"type\":\"order\"}"));
        } finally {
            KafkaTestClient.deleteTopic(in1);
            KafkaTestClient.deleteTopic(in2);
            KafkaTestClient.deleteTopic(out2);
            KafkaTestClient.deleteGroup("sync." + blocked);
            KafkaTestClient.deleteGroup("sync." + open);
        }
    }

    private static String kafka(String topic) {
        return new KafkaFixture(topic).fromYaml();
    }

    /** One counter of a route in the statistics file, or 0 while the file or the route is missing. */
    private static long stat(Path file, String route, String name) throws Exception {
        if (!Files.exists(file)) {
            return 0;
        }
        return Json.parse(Files.readString(file)).path("routes").path(route).path(name).asLong();
    }
}
