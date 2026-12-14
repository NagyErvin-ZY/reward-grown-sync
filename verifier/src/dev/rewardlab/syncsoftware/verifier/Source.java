package dev.rewardlab.syncsoftware.verifier;

public interface Source {
    String system();                 // "kafka" | "nats" | "postgres" | "couchbase"
    String place();                  // topic, subject, table or feed
    String yaml(int ackWaitMs);      // YAML flow mapping for `from:`
    void emit(java.util.List<Event> events) throws Exception;                 // in order, one lane (kafka: partition 0)
    void emit(int partition, java.util.List<Event> events) throws Exception;  // kafka only; others ignore the partition
}
