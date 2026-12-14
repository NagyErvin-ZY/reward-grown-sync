package dev.rewardlab.syncsoftware.spec;

/**
 * The connection blocks of the YAML file. A block is null when the file does not have it.
 *
 * @param kafkaBootstrap the Kafka bootstrap servers, or null when there is no Kafka block
 * @param natsUrl the NATS server URL, or null when there is no NATS block
 * @param postgres the Postgres block
 * @param couchbase the Couchbase block
 */
public record Connections(String kafkaBootstrap, String natsUrl, Postgres postgres, Couchbase couchbase) {

    /** The Postgres block. */
    public record Postgres(String url, String user, String password) {
    }

    /** The Couchbase block. */
    public record Couchbase(String connection, String user, String password, String bucket) {
    }
}
