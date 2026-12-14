package dev.rewardlab.syncsoftware.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.TextNode;
import dev.rewardlab.syncsoftware.json.PathExpr;
import dev.rewardlab.syncsoftware.spec.Config;
import dev.rewardlab.syncsoftware.spec.MapField;
import dev.rewardlab.syncsoftware.spec.RetryPolicy;
import dev.rewardlab.syncsoftware.spec.RouteSpec;
import dev.rewardlab.syncsoftware.spec.SinkSpec;
import dev.rewardlab.syncsoftware.spec.SourceSpec;
import dev.rewardlab.syncsoftware.spec.SystemKind;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ConfigLoaderTest {

    private static final String CONNECTIONS = """
            connections:
              kafka: { bootstrap: "127.0.0.1:19092" }
              nats: { url: "nats://127.0.0.1:4222" }
              postgres: { url: "jdbc:postgresql://127.0.0.1:55432/sync", user: sync, password: sync }
              couchbase: { connection: "couchbase://127.0.0.1", user: Administrator, password: password, bucket: sync }
            """;

    private static final String KAFKA_ROUTE = """
            routes:
              - name: r1
                from: { kafka: { topic: in } }
                to: { kafka: { topic: out } }
            """;

    static Stream<Arguments> invalidDocuments() {
        return Stream.of(
                Arguments.of("a list at the top", "- one\n- two\n", "the top level must be a mapping"),
                Arguments.of("an unknown top key", CONNECTIONS + KAFKA_ROUTE + "extra: 1\n", "the key extra is not known"),
                Arguments.of("no routes", CONNECTIONS, "routes must be a list with one route or more"),
                Arguments.of("an empty route list", CONNECTIONS + "routes: []\n",
                        "routes must be a list with one route or more"),
                Arguments.of("a route that is not a mapping", CONNECTIONS + "routes:\n  - 5\n", "must be a mapping"),
                Arguments.of("an invalid route name", CONNECTIONS + KAFKA_ROUTE.replace("name: r1", "name: Bad-Name"),
                        "not a valid name: Bad-Name"),
                Arguments.of("a route key that is not known", CONNECTIONS + KAFKA_ROUTE.replace("name: r1",
                        "name: r1\n    color: red"), "the key color is not known"),
                Arguments.of("a duplicate route name", CONNECTIONS + KAFKA_ROUTE
                        + "  - name: r1\n    from: { kafka: { topic: in2 } }\n    to: { kafka: { topic: out2 } }\n",
                        "the route name r1 occurs twice"),
                Arguments.of("a route without a from", CONNECTIONS + "routes:\n  - name: r1\n    to: { kafka: { topic: out } }\n",
                        "the key from is missing"),
                Arguments.of("a source with two systems", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { kafka: { topic: in }, nats: { stream: s, subject: a } }
                            to: { kafka: { topic: out } }
                        """, "must name exactly one system"),
                Arguments.of("a source with no system", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: {}
                            to: { kafka: { topic: out } }
                        """, "must name exactly one system"),
                Arguments.of("an unknown system", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { redis: { topic: in } }
                            to: { kafka: { topic: out } }
                        """, "is not a system"),
                Arguments.of("a key of a system that is not known", CONNECTIONS + KAFKA_ROUTE.replace("topic: in", "topic: in, extra: 1"),
                        "the key extra is not known"),
                Arguments.of("a topic name with a space", CONNECTIONS + KAFKA_ROUTE.replace("topic: in", "topic: \"a b\""),
                        "not a valid name"),
                Arguments.of("a NATS subject with a wildcard", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { kafka: { topic: in } }
                            to: { nats: { subject: "a.*" } }
                        """, "not a valid name"),
                Arguments.of("a Postgres table with a capital letter", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { postgres: { table: Outbox } }
                            to: { kafka: { topic: out } }
                        """, "not a valid name"),
                Arguments.of("a Couchbase feed with a space", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { couchbase: { feed: "a b" } }
                            to: { kafka: { topic: out } }
                        """, "not a valid name"),
                Arguments.of("a NATS stream with a dot", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { nats: { stream: "a.b", subject: a } }
                            to: { kafka: { topic: out } }
                        """, "not a valid name"),
                Arguments.of("a topic that is not text", CONNECTIONS + KAFKA_ROUTE.replace("topic: in", "topic: 5"),
                        "must be a string"),
                Arguments.of("a block that is not a mapping", CONNECTIONS + KAFKA_ROUTE.replace("{ kafka: { topic: in } }",
                        "{ kafka: 5 }"), "must be a mapping"),
                Arguments.of("a Postgres sink without a mode", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { kafka: { topic: in } }
                            to: { postgres: { table: t } }
                        """, "the key mode is missing"),
                Arguments.of("a Postgres sink with another mode", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { kafka: { topic: in } }
                            to: { postgres: { table: t, mode: replace } }
                        """, "must be append or apply"),
                Arguments.of("a sum without apply", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { kafka: { topic: in } }
                            to: { postgres: { table: t, mode: append, sum: "$.amount" } }
                        """, "sum needs mode apply"),
                Arguments.of("a mode on a Kafka sink", CONNECTIONS + KAFKA_ROUTE.replace("{ kafka: { topic: out } }",
                        "{ kafka: { topic: out, mode: append } }"), "the key mode is not known"),
                Arguments.of("a feed with apply", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { kafka: { topic: in } }
                            to: { couchbase: { feed: f, mode: apply } }
                        """, "a feed is an append sink and a prefix is an apply sink"),
                Arguments.of("a prefix with append", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { kafka: { topic: in } }
                            to: { couchbase: { prefix: p, mode: append } }
                        """, "a feed is an append sink and a prefix is an apply sink"),
                Arguments.of("a Couchbase sink with a feed and a prefix", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { kafka: { topic: in } }
                            to: { couchbase: { feed: f, prefix: p, mode: append } }
                        """, "must have exactly one of feed and prefix"),
                Arguments.of("a DLQ that is an apply sink", CONNECTIONS + KAFKA_ROUTE.replace("to: { kafka: { topic: out } }",
                        "to: { kafka: { topic: out } }\n    dlq: { postgres: { table: t, mode: apply } }"),
                        "must be an append sink"),
                Arguments.of("a DLQ on the source", CONNECTIONS + KAFKA_ROUTE.replace("to: { kafka: { topic: out } }",
                        "to: { kafka: { topic: out } }\n    dlq: { kafka: { topic: in } }"),
                        "the same place as the source"),
                Arguments.of("a sink on the source", CONNECTIONS + KAFKA_ROUTE.replace("topic: out", "topic: in"),
                        "the same place as the source"),
                Arguments.of("a system without a connection block", "routes:\n  - name: r1\n"
                        + "    from: { kafka: { topic: in } }\n    to: { kafka: { topic: out } }\n",
                        "uses kafka, which has no connection block"),
                Arguments.of("a retry maximum below the backoff", CONNECTIONS + KAFKA_ROUTE.replace("to: { kafka: { topic: out } }",
                        "to: { kafka: { topic: out } }\n    retry: { backoff_ms: 500, max_backoff_ms: 100 }"),
                        "max_backoff_ms is less than backoff_ms"),
                Arguments.of("a retry value of zero", CONNECTIONS + KAFKA_ROUTE.replace("to: { kafka: { topic: out } }",
                        "to: { kafka: { topic: out } }\n    retry: { max_attempts: 0 }"),
                        "max_attempts must be an integer of 1 or more"),
                Arguments.of("a retry key that is not known", CONNECTIONS + KAFKA_ROUTE.replace("to: { kafka: { topic: out } }",
                        "to: { kafka: { topic: out } }\n    retry: { jitter: 1 }"), "the key jitter is not known"),
                Arguments.of("a where path that is not valid", CONNECTIONS + KAFKA_ROUTE.replace("to: { kafka: { topic: out } }",
                        "to: { kafka: { topic: out } }\n    where: { \"type\": 1 }"), "not a valid path"),
                Arguments.of("a key path that is not valid", CONNECTIONS + KAFKA_ROUTE.replace("to: { kafka: { topic: out } }",
                        "to: { kafka: { topic: out } }\n    key: \"$.a-b\""), "not a valid path"),
                Arguments.of("a sum path that is not valid", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { kafka: { topic: in } }
                            to: { postgres: { table: t, mode: apply, sum: "$.a-b" } }
                        """, "not a valid path"),
                Arguments.of("a map that is not a mapping", CONNECTIONS + KAFKA_ROUTE.replace("to: { kafka: { topic: out } }",
                        "to: { kafka: { topic: out } }\n    map: 5"), "must be a mapping"),
                Arguments.of("a connection key that is not known", CONNECTIONS.replace("bootstrap: \"127.0.0.1:19092\"",
                        "bootstrap: \"127.0.0.1:19092\", extra: 1") + KAFKA_ROUTE, "the key extra is not known"),
                Arguments.of("a connection block without a required key", CONNECTIONS.replace("user: sync, ", "")
                        + "routes:\n  - name: r1\n    from: { postgres: { table: outbox_t } }\n"
                        + "    to: { kafka: { topic: out } }\n",
                        "the key user is missing"),
                Arguments.of("an ack wait of zero", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { nats: { stream: s, subject: a, ack_wait_ms: 0 } }
                            to: { kafka: { topic: out } }
                        """, "ack_wait_ms must be an integer of 1 or more"),
                Arguments.of("an unknown key in a NATS source", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { nats: { stream: s1, subject: a, extra: 1 } }
                            to: { kafka: { topic: out } }
                        """, "the key extra is not known"),
                Arguments.of("an unknown key in a NATS sink", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { kafka: { topic: in } }
                            to: { nats: { subject: a, extra: 1 } }
                        """, "the key extra is not known"),
                Arguments.of("an unknown key in a Postgres source", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { postgres: { table: outbox, extra: 1 } }
                            to: { kafka: { topic: out } }
                        """, "the key extra is not known"),
                Arguments.of("an unknown key in a Postgres sink", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { kafka: { topic: in } }
                            to: { postgres: { table: out, mode: append, extra: 1 } }
                        """, "the key extra is not known"),
                Arguments.of("an unknown key in a Couchbase source", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { couchbase: { feed: f1, extra: 1 } }
                            to: { kafka: { topic: out } }
                        """, "the key extra is not known"),
                Arguments.of("an unknown key in a Couchbase sink", CONNECTIONS + """
                        routes:
                          - name: r1
                            from: { kafka: { topic: in } }
                            to: { couchbase: { prefix: p1, mode: apply, extra: 1 } }
                        """, "the key extra is not known"),
                Arguments.of("an unknown key in a Kafka sink",
                        CONNECTIONS + KAFKA_ROUTE.replace("topic: out", "topic: out, extra: 1"),
                        "the key extra is not known"),
                Arguments.of("an unknown key in the Kafka connection block",
                        CONNECTIONS.replace("bootstrap: \"127.0.0.1:19092\"", "bootstrap: \"127.0.0.1:19092\", extra: 1")
                                + KAFKA_ROUTE,
                        "connections.kafka: the key extra is not known"),
                Arguments.of("an unknown system in the connections",
                        CONNECTIONS.replace("connections:\n", "connections:\n  mongo: { url: x }\n") + KAFKA_ROUTE,
                        "the key mongo is not known"),
                Arguments.of("a NATS sink without a NATS connection",
                        CONNECTIONS.replace("  nats: { url: \"nats://127.0.0.1:4222\" }\n", "")
                                + KAFKA_ROUTE.replace("to: { kafka: { topic: out } }", "to: { nats: { subject: a } }"),
                        "which has no connection block"),
                Arguments.of("a NATS source without a NATS connection",
                        CONNECTIONS.replace("  nats: { url: \"nats://127.0.0.1:4222\" }\n", "")
                                + """
                        routes:
                          - name: r1
                            from: { nats: { stream: s1, subject: a } }
                            to: { kafka: { topic: out } }
                        """, "uses nats, which has no connection block"),
                Arguments.of("a NATS DLQ without a NATS connection",
                        CONNECTIONS.replace("  nats: { url: \"nats://127.0.0.1:4222\" }\n", "") + KAFKA_ROUTE
                                + "    dlq: { nats: { subject: d } }\n",
                        "which has no connection block"),
                Arguments.of("text that is not YAML", "routes: [", "is not readable YAML"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidDocuments")
    void rejectsTheDocumentWithAMessageThatNamesTheProblem(String description, String yaml, String message,
            @TempDir Path directory) throws IOException {
        Path file = Files.writeString(directory.resolve("config.yaml"), yaml);
        assertThatThrownBy(() -> ConfigLoader.load(file))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining(message);
    }

    @Test
    void aMissingFileIsAConfigurationError(@TempDir Path directory) {
        assertThatThrownBy(() -> ConfigLoader.load(directory.resolve("absent.yaml")))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("is not readable YAML");
    }

    @Test
    void parsesEveryPartOfAValidDocument(@TempDir Path directory) throws IOException {
        String yaml = CONNECTIONS + """
                stats_file: /tmp/sync-stats.json
                routes:
                  - name: orders_to_state
                    from: { kafka: { topic: orders } }
                    to: { postgres: { table: order_state, mode: apply, sum: "$.amount" } }
                    where: { "$.type": "order" }
                    key: "$.customer"
                    map: { ref: "$.id", amount: "$.amount", origin: "kafka", absent: "$.missing" }
                    dlq: { nats: { subject: dlq.orders } }
                    retry: { backoff_ms: 10, max_backoff_ms: 50, max_attempts: 3 }
                  - name: feed_to_nats
                    from: { couchbase: { feed: feed1 } }
                    to: { nats: { subject: out.events } }
                  - name: nats_to_couchbase
                    from: { nats: { stream: s1, subject: a.b, ack_wait_ms: 2000 } }
                    to: { couchbase: { prefix: pfx, mode: apply } }
                  - name: outbox_to_append
                    from: { postgres: { table: outbox_t } }
                    to: { postgres: { table: append_t, mode: append } }
                """;
        Path file = Files.writeString(directory.resolve("config.yaml"), yaml);

        Config config = ConfigLoader.load(file);

        assertThat(config.statsFile()).isEqualTo(Path.of("/tmp/sync-stats.json"));
        assertThat(config.connections().kafka().bootstrap()).isEqualTo("127.0.0.1:19092");
        assertThat(config.connections().postgres().user()).isEqualTo("sync");
        assertThat(config.connections().couchbase().bucket()).isEqualTo("sync");
        assertThat(config.routes()).extracting(RouteSpec::name)
                .containsExactly("orders_to_state", "feed_to_nats", "nats_to_couchbase", "outbox_to_append");

        RouteSpec first = config.routes().get(0);
        assertThat(first.from()).isEqualTo(new SourceSpec(SystemKind.KAFKA, "orders", null, 0));
        assertThat(first.to()).isEqualTo(new SinkSpec(SystemKind.POSTGRES, "order_state", true,
                PathExpr.parse("$.amount")));
        assertThat(first.where()).hasSize(1);
        assertThat(first.key()).isEqualTo(PathExpr.parse("$.customer"));
        assertThat(first.map()).containsExactly(
                new MapField("ref", PathExpr.parse("$.id"), null),
                new MapField("amount", PathExpr.parse("$.amount"), null),
                new MapField("origin", null, TextNode.valueOf("kafka")),
                new MapField("absent", PathExpr.parse("$.missing"), null));
        assertThat(first.dlq()).isEqualTo(new SinkSpec(SystemKind.NATS, "dlq.orders", false, null));
        assertThat(first.retry()).isEqualTo(new RetryPolicy(10, 50, 3));

        RouteSpec second = config.routes().get(1);
        assertThat(second.from().system()).isEqualTo(SystemKind.COUCHBASE);
        assertThat(second.where()).isEmpty();
        assertThat(second.key()).isNull();
        assertThat(second.map()).isNull();
        assertThat(second.dlq()).isNull();
        assertThat(second.retry()).isEqualTo(RetryPolicy.DEFAULT);

        RouteSpec third = config.routes().get(2);
        assertThat(third.from()).isEqualTo(new SourceSpec(SystemKind.NATS, "a.b", "s1", 2000));
        assertThat(third.to().apply()).isTrue();

        RouteSpec fourth = config.routes().get(3);
        assertThat(fourth.from().ackWaitMs()).isZero();
        assertThat(fourth.to().apply()).isFalse();
    }

    @Test
    void aRetryMaximumEqualToTheBackoffIsAccepted(@TempDir Path directory) throws IOException {
        Path file = Files.writeString(directory.resolve("config.yaml"), CONNECTIONS + KAFKA_ROUTE.replace(
                "to: { kafka: { topic: out } }",
                "to: { kafka: { topic: out } }\n    retry: { backoff_ms: 100, max_backoff_ms: 100 }"));

        Config config = ConfigLoader.load(file);

        assertThat(config.routes().get(0).retry())
                .isEqualTo(new RetryPolicy(100, 100, RetryPolicy.DEFAULT.maxAttempts()));
    }

    @Test
    void aRetryValueOfOneIsAccepted(@TempDir Path directory) throws IOException {
        Path file = Files.writeString(directory.resolve("config.yaml"), CONNECTIONS + KAFKA_ROUTE.replace(
                "to: { kafka: { topic: out } }",
                "to: { kafka: { topic: out } }\n    retry: { max_attempts: 1 }"));

        assertThat(ConfigLoader.load(file).routes().get(0).retry().maxAttempts()).isEqualTo(1);
    }

    @Test
    void aCouchbaseFeedAndPrefixKeepTheirNames(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("config.yaml");
        Files.writeString(file, CONNECTIONS + """
                routes:
                  - name: r1
                    from: { couchbase: { feed: feed_in } }
                    to: { couchbase: { prefix: state_p, mode: apply, sum: "$.amount" } }
                """);

        RouteSpec route = ConfigLoader.load(file).routes().get(0);

        assertThat(route.from().name()).isEqualTo("feed_in");
        assertThat(route.to().name()).isEqualTo("state_p");
    }

    @Test
    void aNatsSourceWithoutAckWaitGetsTheDefault(@TempDir Path directory) throws IOException {
        String yaml = CONNECTIONS + """
                routes:
                  - name: r1
                    from: { nats: { stream: s1, subject: a } }
                    to: { kafka: { topic: out } }
                """;
        Path file = Files.writeString(directory.resolve("config.yaml"), yaml);

        assertThat(ConfigLoader.load(file).routes().get(0).from().ackWaitMs()).isEqualTo(30000);
        assertThat(ConfigLoader.load(file).statsFile()).isNull();
    }
}
