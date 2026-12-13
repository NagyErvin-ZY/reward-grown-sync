package dev.rewardlab.syncsoftware.it;

import dev.rewardlab.syncsoftware.it.couchbase.CouchbaseFixture;
import dev.rewardlab.syncsoftware.it.kafka.KafkaFixture;
import dev.rewardlab.syncsoftware.it.model.SinkFixture;
import dev.rewardlab.syncsoftware.it.model.TestNames;
import dev.rewardlab.syncsoftware.it.nats.NatsFixture;
import dev.rewardlab.syncsoftware.it.postgres.PostgresFixture;

/** The six kinds of sink: three append sinks and three apply sinks. Each call gives its own unique names. */
enum SinkKind {
    KAFKA(false) {
        @Override
        SinkFixture fixture() {
            return new KafkaFixture(TestNames.topic("snk"));
        }
    },
    NATS(false) {
        @Override
        SinkFixture fixture() {
            return new NatsFixture(TestNames.topic("snk"), TestNames.subject("snk"));
        }
    },
    POSTGRES_APPEND(false) {
        @Override
        SinkFixture fixture() {
            return PostgresFixture.append(TestNames.lower("snk"));
        }
    },
    COUCHBASE_APPEND(false) {
        @Override
        SinkFixture fixture() {
            return CouchbaseFixture.appendFeed(TestNames.topic("snk"));
        }
    },
    POSTGRES_APPLY(true) {
        @Override
        SinkFixture fixture() {
            return PostgresFixture.apply(TestNames.lower("snk"));
        }
    },
    COUCHBASE_APPLY(true) {
        @Override
        SinkFixture fixture() {
            return CouchbaseFixture.apply(TestNames.topic("snk"));
        }
    };

    private final boolean apply;

    SinkKind(boolean apply) {
        this.apply = apply;
    }

    /** True for the apply sinks, which keep one state for each key. */
    boolean apply() {
        return apply;
    }

    abstract SinkFixture fixture();
}
