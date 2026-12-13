package dev.rewardlab.syncsoftware.spec;

/**
 * The connection blocks of the YAML file. A block is null when the file does not have it.
 *
 * @param kafka the Kafka block
 * @param nats the NATS block
 * @param postgres the Postgres block
 * @param couchbase the Couchbase block
 */
public record Connections(Kafka kafka, Nats nats, Postgres postgres, Couchbase couchbase) {

    /** The Kafka block. */
    public record Kafka(String bootstrap) {
    }

    /** The NATS block. */
    public record Nats(String url) {
    }

    /** The Postgres block. */
    public record Postgres(String url, String user, String password) {
    }

    /** The Couchbase block. */
    public record Couchbase(String connection, String user, String password, String bucket) {
    }
}
