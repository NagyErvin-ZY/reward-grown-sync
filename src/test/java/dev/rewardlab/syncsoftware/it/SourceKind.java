package dev.rewardlab.syncsoftware.it;

import dev.rewardlab.syncsoftware.it.couchbase.CouchbaseFixture;
import dev.rewardlab.syncsoftware.it.kafka.KafkaFixture;
import dev.rewardlab.syncsoftware.it.model.SourceFixture;
import dev.rewardlab.syncsoftware.it.model.TestNames;
import dev.rewardlab.syncsoftware.it.nats.NatsFixture;
import dev.rewardlab.syncsoftware.it.postgres.PostgresFixture;

/** The four kinds of source. Each call gives the new source its own unique names. */
enum SourceKind {
    KAFKA {
        @Override
        SourceFixture fixture() {
            return new KafkaFixture(TestNames.topic("src"));
        }
    },
    NATS {
        @Override
        SourceFixture fixture() {
            return new NatsFixture(TestNames.topic("src"), TestNames.subject("src"));
        }
    },
    POSTGRES {
        @Override
        SourceFixture fixture() {
            return PostgresFixture.outbox(TestNames.lower("src"));
        }
    },
    COUCHBASE {
        @Override
        SourceFixture fixture() {
            return CouchbaseFixture.sourceFeed(TestNames.topic("src"));
        }
    };

    abstract SourceFixture fixture();
}
