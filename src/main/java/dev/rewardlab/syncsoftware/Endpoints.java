package dev.rewardlab.syncsoftware;

import dev.rewardlab.syncsoftware.couchbase.CouchbaseApplySink;
import dev.rewardlab.syncsoftware.couchbase.CouchbaseFeedSink;
import dev.rewardlab.syncsoftware.couchbase.CouchbaseFeedSource;
import dev.rewardlab.syncsoftware.engine.EndpointFactory;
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
import dev.rewardlab.syncsoftware.spec.RouteSpec;
import dev.rewardlab.syncsoftware.spec.SinkSpec;
import dev.rewardlab.syncsoftware.spec.SourceSpec;

/** Opens the vendor object for each endpoint. Nothing connects here: each object connects on first use. */
public final class Endpoints implements EndpointFactory {

    private final Connections connections;

    public Endpoints(Connections connections) {
        this.connections = connections;
    }

    @Override
    public Source source(RouteSpec route) {
        SourceSpec from = route.from();
        return switch (from.system()) {
            case KAFKA -> new KafkaSource(connections.kafka(), route.name(), from.name());
            case NATS -> new NatsSource(connections.nats(), route.name(), from.stream(), from.name(), from.ackWaitMs());
            case POSTGRES -> new PostgresOutboxSource(connections.postgres(), route.name(), from.name());
            case COUCHBASE -> new CouchbaseFeedSource(connections.couchbase(), route.name(), from.name());
        };
    }

    @Override
    public Sink sink(SinkSpec target, String route) {
        return switch (target.system()) {
            case KAFKA -> new KafkaSink(connections.kafka(), target.name());
            case NATS -> new NatsSink(connections.nats(), target.name());
            case POSTGRES -> target.apply()
                    ? new PostgresApplySink(connections.postgres(), route, target.name())
                    : new PostgresAppendSink(connections.postgres(), target.name());
            case COUCHBASE -> target.apply()
                    ? new CouchbaseApplySink(connections.couchbase(), route, target.name())
                    : new CouchbaseFeedSink(connections.couchbase(), target.name());
        };
    }
}
