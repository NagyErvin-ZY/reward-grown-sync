package dev.rewardlab.syncsoftware;

import static org.assertj.core.api.Assertions.assertThat;

import dev.rewardlab.syncsoftware.couchbase.CouchbaseApplySink;
import dev.rewardlab.syncsoftware.couchbase.CouchbaseFeedSink;
import dev.rewardlab.syncsoftware.couchbase.CouchbaseFeedSource;
import dev.rewardlab.syncsoftware.engine.Sink;
import dev.rewardlab.syncsoftware.engine.Source;
import dev.rewardlab.syncsoftware.kafka.KafkaSink;
import dev.rewardlab.syncsoftware.kafka.KafkaSource;
import dev.rewardlab.syncsoftware.nats.NatsSink;
import dev.rewardlab.syncsoftware.nats.NatsSource;
import dev.rewardlab.syncsoftware.postgres.PostgresApplySink;
import dev.rewardlab.syncsoftware.postgres.PostgresAppendSink;
import dev.rewardlab.syncsoftware.postgres.PostgresOutboxSource;
import dev.rewardlab.syncsoftware.spec.Connections;
import dev.rewardlab.syncsoftware.spec.RetryPolicy;
import dev.rewardlab.syncsoftware.spec.RouteSpec;
import dev.rewardlab.syncsoftware.spec.SinkSpec;
import dev.rewardlab.syncsoftware.spec.SourceSpec;
import dev.rewardlab.syncsoftware.spec.SystemKind;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Each endpoint opens its vendor object without a connection. The tests check the class that each form maps to. */
class EndpointsTest {

    private final Endpoints endpoints = new Endpoints(new Connections(
            new Connections.Kafka("127.0.0.1:1"),
            new Connections.Nats("nats://127.0.0.1:1"),
            new Connections.Postgres("jdbc:postgresql://127.0.0.1:1/sync", "sync", "sync"),
            new Connections.Couchbase("couchbase://127.0.0.1:1", "Administrator", "password", "sync")));

    private static RouteSpec route(SourceSpec from, SinkSpec to) {
        return new RouteSpec("r1", from, to, null, Map.of(), null, null, RetryPolicy.DEFAULT);
    }

    @Test
    void eachSourceFormOpensItsVendorSource() {
        assertSource(new SourceSpec(SystemKind.KAFKA, "in", null, 0), KafkaSource.class);
        assertSource(new SourceSpec(SystemKind.NATS, "in.events", "in", 2000), NatsSource.class);
        assertSource(new SourceSpec(SystemKind.POSTGRES, "outbox", null, 0), PostgresOutboxSource.class);
        assertSource(new SourceSpec(SystemKind.COUCHBASE, "feed", null, 0), CouchbaseFeedSource.class);
    }

    @Test
    void eachSinkFormOpensItsVendorSink() {
        assertSink(new SinkSpec(SystemKind.KAFKA, "out", false, null), KafkaSink.class);
        assertSink(new SinkSpec(SystemKind.NATS, "out.events", false, null), NatsSink.class);
        assertSink(new SinkSpec(SystemKind.POSTGRES, "append", false, null), PostgresAppendSink.class);
        assertSink(new SinkSpec(SystemKind.POSTGRES, "state", true, null), PostgresApplySink.class);
        assertSink(new SinkSpec(SystemKind.COUCHBASE, "feed", false, null), CouchbaseFeedSink.class);
        assertSink(new SinkSpec(SystemKind.COUCHBASE, "prefix", true, null), CouchbaseApplySink.class);
    }

    private void assertSource(SourceSpec from, Class<? extends Source> expected) {
        RouteSpec route = route(from, new SinkSpec(SystemKind.KAFKA, "out", false, null));
        try (Source source = endpoints.source(route)) {
            assertThat(source).isInstanceOf(expected);
        }
    }

    private void assertSink(SinkSpec to, Class<? extends Sink> expected) {
        try (Sink sink = endpoints.sink(to, "r1")) {
            assertThat(sink).isInstanceOf(expected);
        }
    }
}
