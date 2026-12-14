package dev.rewardlab.syncsoftware.verifier;

public interface Sink {
    String kind();                   // "kafka" | "nats" | "postgres.append" | "postgres.apply" | "couchbase.append" | "couchbase.apply"
    boolean append();
    String place();
    String yaml(String sumPath);     // YAML flow mapping for `to:` or `dlq:`; sumPath null = no sum key (ignored by append sinks)
    java.util.List<Entry> entries() throws Exception;                  // append sinks: ALL entries now, in sink order
    java.util.Map<String, State> states() throws Exception;            // apply sinks: ALL states now, by key
}
